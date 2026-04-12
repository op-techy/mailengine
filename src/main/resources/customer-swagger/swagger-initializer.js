// Patched Swagger UI initializer that adds ngrok-skip-browser-warning header
window.onload = function() {
    // Begin default SpringDoc initializer logic (copied from original)
    window.ui = SwaggerUIBundle({
        url: "./v3/api-docs",
        dom_id: '#swagger-ui',
        presets: [
            SwaggerUIBundle.presets.apis,
            SwaggerUIStandalonePreset
        ],
        plugins: [
            SwaggerUIBundle.plugins.DownloadUrl
        ],
        layout: "StandaloneLayout",
        // --- Custom request interceptor ---
        requestInterceptor: function(request) {
            request.headers['ngrok-skip-browser-warning'] = 'true';
            return request;
        }
    });
    // End default initializer
};