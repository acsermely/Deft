#!/bin/sh
# Installs Barebone on Linux:  curl -fsSL https://barebone.dev/install.sh | sh
# Adds Barebone's package repository and its key to apt or pacman and installs Barebone from it, so updates come with the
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

# Everything is in a function that is called on the last line, so a script cut off halfway does nothing.
main() {
	[ "$(uname -s)" = Linux ] || fail "this script is for Linux. See $SITE"
	[ "$(uname -m)" = x86_64 ] || fail "there is only a build for x86_64 so far, not $(uname -m)."
	command -v curl >/dev/null 2>&1 || fail "curl is needed."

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
