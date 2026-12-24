package io.agentiam;
import org.springframework.context.MessageSource;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;
@RestControllerAdvice public class ApiErrors {
 private final MessageSource messages;
 ApiErrors(MessageSource messages){this.messages=messages;}
 @ExceptionHandler(ResponseStatusException.class) ResponseEntity<Map<String,String>> known(ResponseStatusException e,Locale locale){
  String code=e.getReason();if(code==null||!Set.of("INVALID_REQUEST","INVALID_CREDENTIAL","PROVISIONING_FAILED","BINDING_SUBJECT_IMMUTABLE","RATE_LIMITED","GROUP_CONFLICT").contains(code))code="REQUEST_FAILED";
  return ResponseEntity.status(e.getStatusCode()).body(Map.of("code",code,"message",messages.getMessage(code,null,code,locale)));
 }
 @ExceptionHandler({IllegalArgumentException.class,java.text.ParseException.class,com.nimbusds.jose.JOSEException.class}) ResponseEntity<Map<String,String>> invalid(Locale locale){return ResponseEntity.badRequest().body(Map.of("code","INVALID_REQUEST","message",messages.getMessage("INVALID_REQUEST",null,"Invalid request",locale)));}
}
