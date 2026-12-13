package cn.edu.group2.academic;

import java.time.Duration;
import java.util.Map;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    static final String REMEMBER_COOKIE="__Secure-academic-remember";
    private final AuthService auth;
    AuthController(AuthService auth) {this.auth=auth;}
    record Login(@NotBlank @Size(max=80) String username,@NotBlank @Size(max=128) String password,Boolean remember) {}
    record Register(@NotBlank @Size(max=80) String username,@NotBlank @Size(max=128) String password,@NotBlank @Size(max=100) String displayName) {}
    @PostMapping("/login") Object login(@Valid @RequestBody Login body,
            @CookieValue(name=REMEMBER_COOKIE,required=false) String previous,HttpServletResponse response,HttpServletRequest request) {
        String device=java.util.Objects.toString(request.getHeader("User-Agent"),"").replaceAll("[\\p{Cntrl}]","");
        var login=auth.login(body.username(),body.password(),Boolean.TRUE.equals(body.remember()),previous,device.substring(0,Math.min(180,device.length())));
        if(login.rememberToken()!=null||previous!=null) rememberCookie(response,login.rememberToken());
        return login.session();
    }
    @PostMapping(value="/restore",consumes=MediaType.APPLICATION_JSON_VALUE)
    Object restore(@CookieValue(name=REMEMBER_COOKIE,required=false) String remember,HttpServletResponse response) {
        if(remember==null) {
            response.setStatus(HttpServletResponse.SC_NO_CONTENT);
            return null;
        }
        try {return auth.restore(remember);}
        catch(ApiException error) {
            if(error.status!=401) throw error;
            rememberCookie(response,null);
            response.setStatus(HttpServletResponse.SC_NO_CONTENT);
            return null;
        }
    }
    @PostMapping("/register") Object register(@Valid @RequestBody Register body) {return auth.register(body.username(),body.password(),body.displayName());}
    @GetMapping("/me") Object me(HttpServletRequest request) {return auth.profile(auth.require(request));}
    @PostMapping("/logout") Object logout(HttpServletRequest request,
            @CookieValue(name=REMEMBER_COOKIE,required=false) String remember,HttpServletResponse response) {
        if(auth.logout(request,remember)) rememberCookie(response,null);
        return Map.of("message","已退出");
    }
    private static void rememberCookie(HttpServletResponse response,String token) {
        response.addHeader(HttpHeaders.SET_COOKIE,ResponseCookie.from(REMEMBER_COOKIE,token==null?"":token)
            .maxAge(token==null?Duration.ZERO:AuthService.REMEMBER_FOR).path("/api/auth")
            .secure(true).httpOnly(true).sameSite("Strict").build().toString());
    }
}
