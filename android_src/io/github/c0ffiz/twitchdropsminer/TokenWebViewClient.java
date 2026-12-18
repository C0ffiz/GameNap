package io.github.c0ffiz.twitchdropsminer;

import android.graphics.Bitmap;
import android.net.Uri;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;

/**
 * WebViewClient for the Twitch website login (OAuth implicit grant, see
 * core/browser_login.py). It watches every navigation and keeps the first URL
 * that carries "#access_token=" on a twitch.tv host, then stops loading it.
 *
 * Capturing here, at navigation time, matters: Twitch redirects the token URL
 * (www.twitch.tv/#access_token=...) to m.twitch.tv for mobile browsers, and the
 * site's scripts may rewrite the address bar right after, so polling
 * WebView.getUrl() from Python can miss it. Python only reads the getters,
 * which are safe to call from any thread.
 */
public class TokenWebViewClient extends WebViewClient {
    private volatile String capturedUrl = null;
    private volatile String lastUrl = "";

    public String getCapturedUrl() {
        return capturedUrl;
    }

    public String getLastUrl() {
        return lastUrl;
    }

    private static boolean isTwitchHost(String host) {
        return host != null && (host.equals("twitch.tv") || host.endsWith(".twitch.tv"));
    }

    /** Remember the URL; return true if it is the post-login redirect with the token. */
    private boolean check(String url) {
        if (url == null) {
            return false;
        }
        lastUrl = url;
        if (capturedUrl != null) {
            return true;
        }
        try {
            Uri uri = Uri.parse(url);
            String fragment = uri.getEncodedFragment();
            if ("https".equals(uri.getScheme()) && isTwitchHost(uri.getHost())
                    && fragment != null && fragment.contains("access_token=")) {
                capturedUrl = url;
                return true;
            }
        } catch (Exception ignored) {
            // malformed URL: not the one we want
        }
        return false;
    }

    @Override
    public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
        if (check(request.getUrl().toString())) {
            view.stopLoading();
            return true;
        }
        return false;
    }

    @Override
    @SuppressWarnings("deprecation")
    public boolean shouldOverrideUrlLoading(WebView view, String url) {
        if (check(url)) {
            view.stopLoading();
            return true;
        }
        return false;
    }

    @Override
    public void onPageStarted(WebView view, String url, Bitmap favicon) {
        super.onPageStarted(view, url, favicon);
        if (check(url)) {
            view.stopLoading();
        }
    }

    @Override
    public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
        super.doUpdateVisitedHistory(view, url, isReload);
        check(url);
    }

    @Override
    public void onPageFinished(WebView view, String url) {
        super.onPageFinished(view, url);
        check(url);
    }
}
