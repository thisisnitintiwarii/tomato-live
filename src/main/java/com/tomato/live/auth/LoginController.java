package com.tomato.live.auth;

import com.tomato.live.user.User;
import com.tomato.live.user.UserRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;

@RestController
public class LoginController {
    private final UserRepository users;
    private final TokenService tokens;
    private final PasswordEncoder passwords;
    private final String dummyHash;

    public LoginController(UserRepository users, TokenService tokens, PasswordEncoder passwords) {
        this.users = users;
        this.tokens = tokens;
        this.passwords = passwords;
        this.dummyHash = passwords.encode(java.util.UUID.randomUUID().toString());
    }

    record Login(@Schema(example = "rider@example.invalid") @NotBlank @Email @Size(max = 255) String email,
                 @Schema(format = "password", example = "<your-password>", description = "Up to 72 UTF-8 bytes")
                 @NotBlank @Size(max = 72) String password) {
        // BCrypt limits the encoded byte count, including multibyte characters.
        @Schema(hidden = true)
        @AssertTrue
        public boolean isPasswordWithinLimit() {
            return password == null || password.getBytes(StandardCharsets.UTF_8).length <= 72;
        }
    }
    record AccessToken(@Schema(example = "<jwt>") String token) {}

    @Operation(tags = "Authentication", summary = "Sign in with an existing active account",
            description = "Returns a raw JWT valid for one hour. Evaluation actors already have tokens.",
            responses = {
                @ApiResponse(responseCode = "200", description = "Authenticated",
                        content = @Content(mediaType = "application/json", schema = @Schema(implementation = AccessToken.class))),
                @ApiResponse(responseCode = "400", description = "Malformed JSON or invalid email or password format",
                        content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrors.ErrorBody.class),
                                examples = @ExampleObject(value = "{\"status\":400,\"message\":\"Invalid request\"}"))),
                @ApiResponse(responseCode = "401", description = "Invalid credentials or inactive account",
                        content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrors.ErrorBody.class),
                                examples = @ExampleObject(value = "{\"status\":401,\"message\":\"Invalid credentials\"}")))
            })
    @PostMapping("/api/auth/login")
    AccessToken login(@RequestBody @Valid Login login) {
        var account = users.findByEmail(login.email());
        // Perform a BCrypt check even for unknown email addresses.
        boolean valid = account.map(user -> user.matchesPassword(login.password(), passwords))
                .orElseGet(() -> passwords.matches(login.password(), dummyHash));
        User user = account.filter(User::isActive).filter(u -> valid)
                .orElseThrow(() -> new BadCredentialsException("Invalid credentials"));
        return new AccessToken(tokens.issue(user));
    }
}
