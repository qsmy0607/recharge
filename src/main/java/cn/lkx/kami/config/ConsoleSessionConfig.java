package cn.lkx.kami.config;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.session.web.http.DefaultCookieSerializer;
@Configuration
public class ConsoleSessionConfig {
 @Bean public DefaultCookieSerializer cookieSerializer(){
  DefaultCookieSerializer cookie=new DefaultCookieSerializer();
  cookie.setUseHttpOnlyCookie(true);cookie.setSameSite("Strict");cookie.setCookiePath("/");
  cookie.setRememberMeRequestAttribute("consoleRemember");
  return cookie;
 }
}
