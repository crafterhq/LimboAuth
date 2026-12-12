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

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import net.elytrium.limboauth.dependencies.crafter.model.CrafterResponse;
import net.elytrium.limboauth.model.RegisteredPlayer;
import org.slf4j.Logger;

/**
 * Handles authentication logic for Crafter CMS integration.
 */
public class CrafterAuthHandler {
  private final CrafterAPIClient apiClient;
  private final Logger logger;

  /** Distinct players seen per IP in the current window, to spot a proxy that hides player IPs */
  private static final int SHARED_IP_PLAYERS = 5;
  private static final long SHARED_IP_WINDOW_MILLIS = 10 * 60 * 1000L;
  private static final long SHARED_IP_WARN_EVERY_MILLIS = 60 * 60 * 1000L;
  private final Map<String, Map<String, Long>> playersByIp = new ConcurrentHashMap<>();
  private volatile long lastSharedIpWarning;

  public CrafterAuthHandler(CrafterAPIClient apiClient, Logger logger) {
    this.apiClient = apiClient;
    this.logger = logger;
  }

  /**
   * Check if a user exists in Crafter CMS.
   *
   * @param username The username to check
   * @param ipAddress The player IP address
   * @return CompletableFuture that completes with user info or null if not found
   */
  public CompletableFuture<RegisteredPlayer> checkUserExists(String username, String ipAddress) {
    if (!this.apiClient.isInitialized()) {
      this.logger.warn("Crafter CMS API not initialized, cannot check user existence");
      return CompletableFuture.completedFuture(null);
    }

    return this.apiClient.checkUserExists(username, ipAddress)
        .thenApply(response -> {
          if (response.isSuccess() && response.hasUserData()) {
            // User exists in Crafter CMS, create a RegisteredPlayer object
            RegisteredPlayer player = new RegisteredPlayer();
            player.setNickname(username); // This also sets lowercase nickname
            player.setHash(""); // Empty hash indicates external account
            player.setPremiumUuid(""); // Will be set when player connects
            return player;
          } else {
            // User not found in Crafter CMS
            return null;
          }
        })
        .exceptionally(throwable -> {
          this.logger.error("Error checking user existence in Crafter CMS: " + throwable.getMessage(), throwable);
          return null;
        });
  }

  /**
   * Check if a user exists in Crafter CMS without specifying IP.
   *
   * @param username The username to check
   * @return CompletableFuture that completes with user info or null if not found
   */
  public CompletableFuture<RegisteredPlayer> checkUserExists(String username) {
    return this.checkUserExists(username, null);
  }

  /**
   * Authenticate a user with Crafter CMS.
   *
   * @param username The username
   * @param password The password
   * @param ipAddress The user's IP address for backend IP limit checks
   * @return CompletableFuture that completes with CrafterResponse
   */
  public CompletableFuture<CrafterResponse> authenticateUser(String username, String password, String ipAddress) {
    if (!this.apiClient.isInitialized()) {
      this.logger.warn("Crafter CMS API not initialized, cannot authenticate user");
      return CompletableFuture.completedFuture(new CrafterResponse(false, "Crafter CMS API not initialized"));
    }

    this.noteSignInIp(username, ipAddress);
    return this.apiClient.signIn(username, password, ipAddress)
        .thenApply(response -> {
          if (response.isSuccess()) {
            this.logger.info("User {} authenticated successfully via Crafter CMS (2FA: {}, EmailVerify: {})",
                username, response.isRequires2FA(), response.isRequiresEmailVerification());
          } else {
            this.logger.warn("User {} authentication failed via Crafter CMS: {}", username, response.getMessage());
          }
          return response;
        })
        .exceptionally(throwable -> {
          this.logger.error("Error authenticating user via Crafter CMS: " + throwable.getMessage(), throwable);
          return new CrafterResponse(false, throwable.getMessage());
        });
  }

  /**
   * Register a new user with Crafter CMS.
   *
   * @param username The username
   * @param email The email
   * @param password The password
   * @param passwordConfirm The password confirmation
   * @param ipAddress The user's IP address for backend IP limit checks
   * @return CompletableFuture that completes with CrafterResponse
   */
  public CompletableFuture<CrafterResponse> registerUser(String username, String email, String password,
      String passwordConfirm, String ipAddress) {
    if (!this.apiClient.isInitialized()) {
      this.logger.warn("Crafter CMS API not initialized, cannot register user");
      return CompletableFuture.completedFuture(new CrafterResponse(false, "Crafter CMS API not initialized"));
    }

    return this.apiClient.signUp(username, email, password, passwordConfirm, ipAddress)
        .thenApply(response -> {
          if (response.isSuccess()) {
            this.logger.info("User {} registered successfully via Crafter CMS", username);
          } else {
            this.logger.warn("User {} registration failed via Crafter CMS: {}", username, response.getMessage());
          }
          return response;
        })
        .exceptionally(throwable -> {
          this.logger.error("Error registering user via Crafter CMS: " + throwable.getMessage(), throwable);
          return new CrafterResponse(false, throwable.getMessage());
        });
  }

  /**
   * Verify 2FA code.
   *
   * @param tempToken The temp JWT token
   * @param code The 2FA code
   * @param method The method
   * @param ipAddress The player IP
   * @return The response
   */
  public CompletableFuture<CrafterResponse> verify2FA(String tempToken, String code, String method, String ipAddress) {
    if (!this.apiClient.isInitialized()) {
      return CompletableFuture.completedFuture(new CrafterResponse(false, "Crafter CMS API not initialized"));
    }
    return this.apiClient.verify2FA(tempToken, code, method, ipAddress);
  }

  /**
   * Resend 2FA code (via email or discord).
   *
   * @param tempToken The temp JWT token
   * @param method The primary method ('email' or 'discord')
   * @param ipAddress The player IP
   * @return The response
   */
  public CompletableFuture<CrafterResponse> resend2FACode(String tempToken, String method, String ipAddress) {
    if (!this.apiClient.isInitialized()) {
      return CompletableFuture.completedFuture(new CrafterResponse(false, "Crafter CMS API not initialized"));
    }
    if ("discord".equalsIgnoreCase(method)) {
      return this.apiClient.send2FADiscordCode(tempToken, ipAddress);
    } else {
      return this.apiClient.send2FAEmailCode(tempToken, ipAddress);
    }
  }

  /**
   * Verify email OTP code during login.
   *
   * @param tempToken The temp JWT token
   * @param code The 6-digit OTP code
   * @param ipAddress The player IP
   * @return The response
   */
  public CompletableFuture<CrafterResponse> verifyLoginEmail(String tempToken, String code, String ipAddress) {
    if (!this.apiClient.isInitialized()) {
      return CompletableFuture.completedFuture(new CrafterResponse(false, "Crafter CMS API not initialized"));
    }
    return this.apiClient.verifyLoginEmail(tempToken, code, ipAddress);
  }

  /**
   * Resend login email OTP code.
   *
   * @param tempToken The temp JWT token
   * @param ipAddress The player IP
   * @return The response
   */
  public CompletableFuture<CrafterResponse> resendLoginEmail(String tempToken, String ipAddress) {
    if (!this.apiClient.isInitialized()) {
      return CompletableFuture.completedFuture(new CrafterResponse(false, "Crafter CMS API not initialized"));
    }
    return this.apiClient.resendLoginEmail(tempToken, ipAddress);
  }

  /**
   * Update temporary email for in-game registered account.
   *
   * @param tempToken The temp JWT token
   * @param email The new real email address
   * @param ipAddress The player IP
   * @return The response
   */
  public CompletableFuture<CrafterResponse> updateTempEmail(String tempToken, String email, String ipAddress) {
    if (!this.apiClient.isInitialized()) {
      return CompletableFuture.completedFuture(new CrafterResponse(false, "Crafter CMS API not initialized"));
    }
    return this.apiClient.updateTempEmail(tempToken, email, ipAddress);
  }

  /**
   * Request password reset for a user with Crafter CMS.
   *
   * @param username The username
   * @param email The email
   * @param ipAddress The user's IP address for backend IP limit checks
   * @return CompletableFuture that completes with password reset result
   */
  public CompletableFuture<Boolean> forgotPassword(String username, String email, String ipAddress) {
    if (!this.apiClient.isInitialized()) {
      this.logger.warn("Crafter CMS API not initialized, cannot process password reset");
      return CompletableFuture.completedFuture(false);
    }

    return this.apiClient.forgotPassword(username, email, ipAddress)
        .thenApply(response -> {
          if (response.isSuccess()) {
            this.logger.info("Password reset requested successfully for user {} via Crafter CMS", username);
            return true;
          } else {
            this.logger.warn("Password reset failed for user {} via Crafter CMS: {}", username, response.getMessage());
            return false;
          }
        })
        .exceptionally(throwable -> {
          this.logger.error("Error processing password reset via Crafter CMS: " + throwable.getMessage(), throwable);
          return false;
        });
  }

  /**
   * Check if the handler is ready to process requests.
   *
   * @return true if ready, false otherwise
   */
  public boolean isReady() {
    return this.apiClient != null && this.apiClient.isInitialized();
  }

  /**
   * Warns (at most hourly) when many different players sign in from one IP: the proxy most likely sits behind DDoS
   * protection without the PROXY protocol, so Crafter cannot tell players apart and its per-IP limits hit everyone.
   */
  private void noteSignInIp(String username, String ipAddress) {
    if (ipAddress == null || username == null) {
      return;
    }
    long now = System.currentTimeMillis();
    Map<String, Long> players = this.playersByIp.computeIfAbsent(ipAddress, ip -> new ConcurrentHashMap<>());
    players.put(username.toLowerCase(Locale.ROOT), now);
    players.values().removeIf(seen -> seen + SHARED_IP_WINDOW_MILLIS < now);
    this.playersByIp.values().removeIf(Map::isEmpty);
    if (players.size() >= SHARED_IP_PLAYERS && now - this.lastSharedIpWarning > SHARED_IP_WARN_EVERY_MILLIS) {
      this.lastSharedIpWarning = now;
      this.logger.warn("{} different players signed in from {} in 10 minutes. If the proxy is behind DDoS protection "
          + "(TCPShield, NeoProtect, ...), enable haproxy-protocol in velocity.toml and the PROXY protocol on the "
          + "protection, otherwise Crafter's per-IP sign-in limits apply to all of them together.",
          players.size(), ipAddress);
    }
  }
}
