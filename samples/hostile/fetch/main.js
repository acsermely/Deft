window.__bareboneFetch = "pending";
fetch("https://example.com/x")
  .then(function () {
    window.__bareboneFetch = "ok";
  })
  .catch(function (e) {
    window.__bareboneFetch = "blocked:" + (e && e.name);
  });
