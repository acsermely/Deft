#!/bin/sh
# Installs Barebone on a Mac or on Linux:  curl -fsSL https://barebone.dev/install.sh | sh
# On a Mac it puts Barebone.app into Applications and opens it; Barebone then finds its own updates.
# On Linux it adds Barebone's package repository and its key to apt or pacman and installs Barebone from it, so updates come with the
# system's own. Remove it with "apt remove barebone", or "pacman -R barebone" and the [barebone] part of /etc/pacman.conf.
set -eu

# Another address is only for trying the script against a local copy of the site.
SITE="${BAREBONE_SITE:-https://barebone.dev}"
# The oldest C library the package runs on (MAX_GLIBC in desktop/scripts/package-linux.sh).
NEEDS_GLIBC=2.39

fail() {
	echo "Barebone: $1" >&2
	exit 1
}

mac() {
	[ "$(sw_vers -productVersion | cut -d. -f1)" -ge 14 ] || fail "it needs macOS 14 or newer."
	# Also true in a terminal that runs as an Intel program.
	[ "$(sysctl -n hw.optional.arm64 2>/dev/null)" = 1 ] || fail "there is only a build for Apple silicon (M1 or later) so far."

	apps=/Applications
	[ -w "$apps" ] || apps="$HOME/Applications"
	mkdir -p "$apps"
	app="$apps/Barebone.app"
	# Next to its place, so putting it there is one step.
	dir="$(mktemp -d "$apps/.Barebone-install.XXXXXX")"
	trap 'rm -rf "$dir"' EXIT
	curl -fL --progress-bar -o "$dir/Barebone.zip" "$SITE/download/Barebone-mac.zip" || fail "could not download Barebone."
	ditto -x -k "$dir/Barebone.zip" "$dir"
	codesign --verify --strict "$dir/Barebone.app" || fail "the download is damaged. Try again."

	# Only Barebone itself; open web apps go on.
	pkill -f "^$app/Contents/MacOS/barebone" || true
	if [ -e "$app" ]; then
		mv "$app" "$dir/old.app" || fail "could not replace $app."
	fi
	if ! mv "$dir/Barebone.app" "$app"; then
		[ ! -e "$dir/old.app" ] || mv "$dir/old.app" "$app"
		fail "could not write $app."
	fi
	open "$app"
	echo "Barebone is installed: it is in the menu bar. Go back to the browser and press Install."
}

# Everything is in a function that is called on the last line, so a script cut off halfway does nothing.
main() {
	command -v curl >/dev/null 2>&1 || fail "curl is needed."
	if [ "$(uname -s)" = Darwin ]; then
		mac
		return
	fi
	[ "$(uname -s)" = Linux ] || fail "this script is for the Mac and Linux. See $SITE"
	[ "$(uname -m)" = x86_64 ] || fail "there is only a build for x86_64 so far, not $(uname -m)."

	if command -v pacman >/dev/null 2>&1; then
		system=arch
	elif command -v apt-get >/dev/null 2>&1; then
		system=debian
		glibc="$(dpkg-query -W -f '${Version}' libc6 2>/dev/null || echo 0)"
		dpkg --compare-versions "$glibc" ge "$NEEDS_GLIBC" ||
			fail "this system is too old. It needs Ubuntu 24.04, Debian 13 or newer."
	else
		fail "there are packages only for Debian, Ubuntu, Arch and systems based on them so far."
	fi

	if [ "$(id -u)" = 0 ]; then
		root=""
	elif command -v sudo >/dev/null 2>&1; then
		root=sudo
	else
		fail "run this as root, or install sudo."
	fi

	dir="$(mktemp -d)"
	trap 'rm -rf "$dir"' EXIT
	curl -fsSL -o "$dir/barebone.gpg" "$SITE/linux/barebone.gpg" || fail "could not download the package key."

	if [ "$system" = debian ]; then
		# The package has the same two files, and keeps them up to date from here on.
		cat >"$dir/barebone.sources" <<-SOURCES
			Types: deb
			URIs: $SITE/linux/apt
			Suites: stable
			Components: main
			Architectures: amd64
			Signed-By: /usr/share/keyrings/barebone.gpg
		SOURCES
		$root install -Dm644 "$dir/barebone.gpg" /usr/share/keyrings/barebone.gpg
		$root install -Dm644 "$dir/barebone.sources" /etc/apt/sources.list.d/barebone.sources
		$root apt-get update
		$root apt-get install -y barebone
	else
		key="$(gpg --batch --show-keys --with-colons "$dir/barebone.gpg" | awk -F: '/^fpr/ { print $10; exit }')"
		[ -n "$key" ] || fail "the package key is not readable."
		$root pacman-key --add "$dir/barebone.gpg"
		$root pacman-key --lsign-key "$key"
		if ! grep -q '^\[barebone\]' /etc/pacman.conf; then
			printf '\n[barebone]\nSigLevel = Required\nServer = %s/linux/arch/$arch\n' "$SITE" |
				$root tee -a /etc/pacman.conf >/dev/null
		fi
		# With a system upgrade, because Arch does not support new packages next to old libraries. That is the user's call,
		# so pacman asks; its question needs the terminal, as this script may itself be the standard input.
		if (: </dev/tty) 2>/dev/null; then
			$root pacman -Syu barebone </dev/tty
		else
			$root pacman -Syu --noconfirm barebone
		fi
	fi
	echo "Barebone is installed. Go back to the browser and press Install."
}

main
