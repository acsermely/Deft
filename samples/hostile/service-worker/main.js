window.__bareboneSw = "none";
try {
  navigator.serviceWorker.register("./sw.js").then(function () {
    window.__bareboneSw = "registered";
  }).catch(function () {
    window.__bareboneSw = "rejected";
  });
} catch (e) {
  window.__bareboneSw = "threw";
}
