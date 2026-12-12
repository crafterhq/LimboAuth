/*
 * Copyright (C) 2021 - 2025 Elytrium
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package net.elytrium.limboauth.dependencies.crafter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.regex.Pattern;
import org.slf4j.Logger;

/**
 * Resolves the CrafterConnect server token (cct_...) sent with every Crafter API request. The backend trusts the
 * player IP header only when this token belongs to a server of the store, so the per-player sign-in limits work.
 */
public final class CrafterServerToken {

  private static final Pattern TOKEN_PATTERN = Pattern.compile("^cct_[A-Za-z0-9_-]{20,100}$");
  private static final Path CRAFTER_CONNECT_CONFIG = Paths.get("plugins", "crafter-connect", "config.yml");

  private CrafterServerToken() {
  }

  /**
   * Use the configured token, otherwise the token of CrafterConnect on the same proxy.
   *
   * @param configured The SERVER_TOKEN setting
   * @param logger The logger instance
   * @return The token, or null when none is available
   */
  public static String resolve(String configured, Logger logger) {
    String token = configured == null ? "" : configured.trim();
    if (isToken(token)) {
      return token;
    }
    if (!token.isEmpty()) {
      logger.warn("server-token is not a valid CrafterConnect server token (cct_...); ignoring it.");
    }

    String shared = readCrafterConnectToken(CRAFTER_CONNECT_CONFIG);
    if (shared != null) {
      logger.info("Using the CrafterConnect server token from {}", CRAFTER_CONNECT_CONFIG);
      return shared;
    }

    logger.warn("No CrafterConnect server token: Crafter sees every player as this proxy's IP, so one player's wrong "
        + "passwords can lock sign-ins for everyone. Set database.server-token or install and connect CrafterConnect.");
    return null;
  }

  static boolean isToken(String value) {
    return value != null && TOKEN_PATTERN.matcher(value).matches();
  }

  /**
   * Read the top-level server-token key of a CrafterConnect config.yml.
   *
   * @param config The config file path
   * @return The token, or null when the file or key is missing or invalid
   */
  static String readCrafterConnectToken(Path config) {
    if (!Files.isReadable(config)) {
      return null;
    }
    try {
      List<String> lines = Files.readAllLines(config, StandardCharsets.UTF_8);
      for (String line : lines) {
        if (!line.startsWith("server-token:")) {
          continue;
        }
        String value = line.substring("server-token:".length()).trim();
        int comment = value.indexOf(" #");
        if (comment >= 0) {
          value = value.substring(0, comment).trim();
        }
        if (value.length() >= 2 && (value.startsWith("\"") && value.endsWith("\"")
            || value.startsWith("'") && value.endsWith("'"))) {
          value = value.substring(1, value.length() - 1);
        }
        return isToken(value) ? value : null;
      }
    } catch (IOException ignored) {
      // Unreadable config: behave as if CrafterConnect were not installed
    }
    return null;
  }
}
