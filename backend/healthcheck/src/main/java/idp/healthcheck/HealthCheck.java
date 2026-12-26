package idp.healthcheck;

import java.net.HttpURLConnection;
import java.net.URI;

/**
 * The health check of a container, whose image has no curl: exits with 0 only when the URL answers 200. It lies in the root of each
 * service jar, outside the nested libraries, so {@code java -cp service.jar} finds it. Hence Java and nothing but the JDK.
 */
public final class HealthCheck {
    private static final int TIMEOUT_MILLIS = 3_000;

    private HealthCheck() {
    }

    public static void main(String[] args) throws Exception {
        if (!answersOk(args[0])) {
            System.exit(1);
        }
    }

    static boolean answersOk(String url) throws Exception {
        var connection = (HttpURLConnection) URI.create(url).toURL().openConnection();
        connection.setConnectTimeout(TIMEOUT_MILLIS);
        connection.setReadTimeout(TIMEOUT_MILLIS);
        connection.setInstanceFollowRedirects(false);
        return connection.getResponseCode() == HttpURLConnection.HTTP_OK;
    }
}
