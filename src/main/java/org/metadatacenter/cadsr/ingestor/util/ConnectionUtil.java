package org.metadatacenter.cadsr.ingestor.util;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.charset.StandardCharsets;

public class ConnectionUtil {

  private static final Logger logger = LoggerFactory.getLogger(ConnectionUtil.class);

  public static String readResponseMessage(InputStream is) {
    StringBuilder sb = new StringBuilder();
    try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
      String messageLine;
      while ((messageLine = br.readLine()) != null) {
        sb.append(messageLine);
      }
    } catch (IOException e) {
      logger.error(e.getMessage());
      throw new RuntimeException(e.getMessage());
    }
    return sb.toString();
  }

  public static HttpURLConnection createAndOpenConnection(String requestMethod, String endpoint, String apiKey) throws IOException {
    try {
      URL url = new URL(endpoint);
      HttpURLConnection conn = (HttpURLConnection) url.openConnection();
      conn.setRequestMethod(requestMethod);
      conn.setDoOutput(true);
      conn.setRequestProperty("Content-Type", "application/json");
      conn.setRequestProperty("Authorization", "apiKey " + apiKey);
      return conn;
    } catch (MalformedURLException e) {
      logger.error(e.getMessage());
      throw new RuntimeException(e.getMessage());
    }
  }

  /**
   * A connection that changes or deletes what is at the endpoint. CEDAR refuses one that does not say which revision
   * it means. caDSR decides what its own categories hold, so this means whichever revision is current.
   */
  public static HttpURLConnection createAndOpenOverwritingConnection(String requestMethod, String endpoint,
                                                                     String apiKey) throws IOException {
    HttpURLConnection conn = createAndOpenConnection(requestMethod, endpoint, apiKey);
    conn.setRequestProperty("If-Match", "*");
    return conn;
  }

  /** The body of an unsuccessful response, which the server sends on the error stream, or "" when it sent none. */
  public static String readErrorMessage(HttpURLConnection conn) {
    InputStream error = conn.getErrorStream();
    return error == null ? "" : readResponseMessage(error);
  }

  public static void logErrorMessageAndThrowException(String message, final HttpURLConnection conn) {
    String response = readErrorMessage(conn);
    logger.error(response);
    throw new RuntimeException(message + "\nError message: " + response);
  }

}
