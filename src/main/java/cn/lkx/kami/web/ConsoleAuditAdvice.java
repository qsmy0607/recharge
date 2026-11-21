package cn.lkx.kami.web;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;
import org.springframework.http.*;
import org.springframework.http.server.*;
import org.springframework.core.MethodParameter;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.jdbc.core.JdbcTemplate;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
@RestControllerAdvice(assignableTypes=ConsoleController.class)
public class ConsoleAuditAdvice implements ResponseBodyAdvice<Object> {
 private final JdbcTemplate db;
 public ConsoleAuditAdvice(JdbcTemplate db){this.db=db;}
 public boolean supports(MethodParameter p,Class<? extends HttpMessageConverter<?>> c){return true;}
 public Object beforeBodyWrite(Object body,MethodParameter p,MediaType type,Class<? extends HttpMessageConverter<?>> c,ServerHttpRequest request,ServerHttpResponse response){
  if(request instanceof ServletServerHttpRequest servlet){
   HttpServletRequest req=servlet.getServletRequest();
   if("POST".equals(req.getMethod())&&req.getAttribute("auditOperation")!=null){
    String actor=String.valueOf(req.getAttribute("auditActor"));
    String result=response instanceof ServletServerHttpResponse r&&r.getServletResponse().getStatus()>=400?"FAILED":"SUCCESS";
    db.update("INSERT INTO admin_operation_logs(actor,operation,details) VALUES(?,?,?)",actor,String.valueOf(req.getAttribute("auditOperation")),result+"; "+String.valueOf(req.getAttribute("auditDetails")));
   }
  }return body;
 }
}
