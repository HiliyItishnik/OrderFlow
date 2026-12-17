package io.orderflow.auth.profile;

import java.util.List;
import java.util.UUID;

import io.orderflow.auth.entity.Role;
import io.orderflow.auth.entity.User;
import io.orderflow.auth.repository.UserRepository;
import io.orderflow.common.web.ApiException;
import io.orderflow.common.web.ApiProblemType;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ProfileController {
    public static final String PATH = "/api/v1/users/me";
    private static final ApiProblemType UNAVAILABLE =
            new ApiProblemType("PROFILE_UNAVAILABLE", HttpStatus.FORBIDDEN, "Profile unavailable");
    private final UserRepository users;

    public ProfileController(UserRepository users) {
        this.users = users;
    }

    @Operation(summary = "Мой профиль", security = @SecurityRequirement(name = "bearerAuth"))
    @GetMapping(PATH)
    public ResponseEntity<Profile> me(@AuthenticationPrincipal Jwt jwt) {
        var user = users.findWithRolesById(UUID.fromString(jwt.getSubject()))
                .filter(User::isEnabled)
                .orElseThrow(() -> new ApiException(UNAVAILABLE, "Профиль недоступен."));
        var roles = user.getRoles().stream().map(Role::getName).sorted().toList();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new Profile(user.getId(), user.getEmail(), roles));
    }

    public record Profile(UUID id, String email, List<String> roles) {
    }
}
