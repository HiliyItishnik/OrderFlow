package io.orderflow.auth.login;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class LoginController {
    public static final String PATH = "/api/v1/auth/login";
    public static final String REFRESH_PATH = "/api/v1/auth/refresh";
    public static final String LOGOUT_PATH = "/api/v1/auth/logout";
    private final LoginService loginService;
    private final RefreshSessionService sessions;

    public LoginController(LoginService loginService, RefreshSessionService sessions) {
        this.loginService = loginService;
        this.sessions = sessions;
    }

    @Operation(summary = "Вход по email и паролю")
    @ApiResponse(responseCode = "200", description = "Токены выданы", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "400", description = "Некорректные данные",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(ref = "#/components/schemas/ApiProblem")))
    @ApiResponse(responseCode = "401", description = "Вход отклонён",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(ref = "#/components/schemas/ApiProblem")))
    @PostMapping(path = PATH, consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<TokenResponse> login(@Valid @RequestBody LoginRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(loginService.login(request));
    }

    @Operation(summary = "Обмен одноразового Refresh Token на новую пару токенов")
    @ApiResponse(responseCode = "200", description = "Токены обновлены", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "400", description = "Некорректные данные",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(ref = "#/components/schemas/ApiProblem")))
    @ApiResponse(responseCode = "401", description = "Требуется повторный вход",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(ref = "#/components/schemas/ApiProblem")))
    @PostMapping(path = REFRESH_PATH, consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<TokenResponse> refresh(@Valid @RequestBody RefreshRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(sessions.refresh(request.refreshToken()));
    }

    @Operation(summary = "Завершение сессии по Refresh Token")
    @ApiResponse(responseCode = "204", description = "Сессия закрыта или отсутствует")
    @ApiResponse(responseCode = "400", description = "Некорректные данные",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(ref = "#/components/schemas/ApiProblem")))
    @PostMapping(path = LOGOUT_PATH, consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Void> logout(@Valid @RequestBody RefreshRequest request) {
        sessions.logout(request.refreshToken());
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }
}
