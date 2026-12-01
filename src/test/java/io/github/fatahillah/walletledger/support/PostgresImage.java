package io.github.fatahillah.walletledger.support;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

/**
 * Reads the postgres image tag from {@code compose.yaml}, the single source of truth, so
 * Testcontainers always runs the same image as {@code docker compose up}.
 */
public final class PostgresImage {

  private static final Pattern IMAGE = Pattern.compile("(?m)^\\s*image:\\s*(postgres:\\S+)\\s*$");

  private PostgresImage() {}

  public static String fromCompose() {
    return fromCompose(Path.of("compose.yaml"));
  }

  static String fromCompose(Path composeFile) {
    try {
      var matcher = IMAGE.matcher(Files.readString(composeFile));
      if (!matcher.find()) {
        throw new IllegalStateException("No 'image: postgres:<tag>' line in " + composeFile);
      }
      return matcher.group(1);
    } catch (IOException e) {
      throw new IllegalStateException("Cannot read " + composeFile.toAbsolutePath(), e);
    }
  }
}
