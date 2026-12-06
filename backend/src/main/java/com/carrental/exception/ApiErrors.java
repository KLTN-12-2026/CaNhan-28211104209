package com.carrental.exception;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.http.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.Map;
import java.util.UUID;
@RestControllerAdvice
public class ApiErrors {
 private static final Logger LOGGER=LoggerFactory.getLogger(ApiErrors.class);
 @ExceptionHandler(org.springframework.web.multipart.MaxUploadSizeExceededException.class)
 ResponseEntity<?> uploadTooLarge(Exception e){return ResponseEntity.status(413).body(Map.of("message","Mỗi ảnh GPLX tối đa 5 MB."));}
 @ExceptionHandler(org.springframework.web.multipart.support.MissingServletRequestPartException.class)
 ResponseEntity<?> missingPart(Exception e){return ResponseEntity.badRequest().body(Map.of("message","Cần chọn đủ hai mặt ảnh GPLX."));}
 @ExceptionHandler(org.springframework.web.HttpRequestMethodNotSupportedException.class)
 ResponseEntity<?> unsupportedMethod(Exception e){return ResponseEntity.status(405).body(Map.of("message","Phương thức không được hỗ trợ."));}
 @ExceptionHandler(AccountDebtException.class) ResponseEntity<?> debt(AccountDebtException e){return ResponseEntity.status(e.status).body(Map.of("message",e.getMessage(),"code","ACCOUNT_HAS_DEBT"));}
 @ExceptionHandler(ActiveBookingOverlapException.class) ResponseEntity<?> activeBookingOverlap(ActiveBookingOverlapException e){return ResponseEntity.status(e.status).body(Map.of("message",e.getMessage(),"code","ACTIVE_BOOKING_OVERLAP"));}
 @ExceptionHandler(DomainException.class) ResponseEntity<?> domain(DomainException e){return ResponseEntity.status(e.status).body(Map.of("message",e.getMessage()));}
 @ExceptionHandler(MethodArgumentNotValidException.class) ResponseEntity<?> validation(MethodArgumentNotValidException e){
  return ResponseEntity.badRequest().body(Map.of("message","Dữ liệu không hợp lệ.","fields",e.getBindingResult().getFieldErrors().stream().map(f->f.getField()+": "+f.getDefaultMessage()).toList()));
 }
 @ExceptionHandler({org.springframework.http.converter.HttpMessageNotReadableException.class,org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class,IllegalArgumentException.class})
 ResponseEntity<?> malformed(Exception e,HttpServletRequest request){
  // Exception messages may echo request values; log only the type and route.
  LOGGER.warn("api_rejected status=400 type={} method={} path={}",e.getClass().getName(),request.getMethod(),request.getRequestURI());
  return ResponseEntity.badRequest().body(Map.of("message","Định dạng dữ liệu không hợp lệ."));
 }
 /** A NullPointerException is a server defect, never a client format error: report 500 and keep the stack trace. */
 @ExceptionHandler(NullPointerException.class)
 ResponseEntity<?> serverDefect(NullPointerException e,HttpServletRequest request){return serverError(e,request);}

 /**
  * ERR-R02 (P4-M4.3): the last handler for any exception nothing above maps. Spring's own answers stay as they were:
  * ErrorResponse types (400/404/405/406/415 …), ResponseStatusException or @ResponseStatus anywhere in the cause chain,
  * and Spring Security exceptions are thrown on to the resolvers and filters that already handle them. Everything else
  * is a server error: 500 with a reference, never the exception text. Errors (not Exceptions) are not caught.
  */
 @ExceptionHandler(Exception.class)
 ResponseEntity<?> unmapped(Exception e,HttpServletRequest request) throws Exception{
  if(handledBySpring(e))throw e;
  return serverError(e,request);
 }

 static boolean handledBySpring(Exception e){
  if(e instanceof org.springframework.web.ErrorResponse)return true;
  if(e instanceof org.springframework.security.access.AccessDeniedException||e instanceof org.springframework.security.core.AuthenticationException)return true;
  var seen=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Throwable,Boolean>());
  for(Throwable t=e;t!=null&&seen.add(t);t=t.getCause()){
   if(t instanceof org.springframework.web.server.ResponseStatusException)return true;
   if(org.springframework.core.annotation.AnnotatedElementUtils.hasAnnotation(t.getClass(),ResponseStatus.class))return true;
  }
  return false;
 }

 private ResponseEntity<?> serverError(Exception e,HttpServletRequest request){
  String reference=UUID.randomUUID().toString().substring(0,8);
  // Exception messages may echo request values or SQL rows: log the type, the stack and the route pattern only.
  LOGGER.error("api_server_error status=500 reference={} type={} method={} route={}\n{}",reference,e.getClass().getName(),request.getMethod(),route(request),stack(e));
  return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("message","Lỗi hệ thống. Vui lòng thử lại; nếu lặp lại, báo mã "+reference+".","reference",reference));
 }

 /** The matched route pattern ("/api/v1/bookings/{id}"), not the path with its ids; "unmatched" without one. */
 static String route(HttpServletRequest request){
  Object pattern=request.getAttribute(org.springframework.web.servlet.HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
  return pattern==null?"unmatched":pattern.toString();
 }

 /** Class names and frames of the exception, its causes and suppressed exceptions, without any message. */
 static String stack(Throwable e){
  var out=new StringBuilder();
  append(out,e,"",java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>()));
  return out.toString();
 }

 private static void append(StringBuilder out,Throwable t,String prefix,java.util.Set<Throwable> seen){
  if(t==null||!seen.add(t))return;
  out.append(prefix).append(t.getClass().getName()).append('\n');
  for(var frame:t.getStackTrace())out.append("\tat ").append(frame).append('\n');
  for(var suppressed:t.getSuppressed())append(out,suppressed,"Suppressed: ",seen);
  append(out,t.getCause(),"Caused by: ",seen);
 }
 @ExceptionHandler({DataIntegrityViolationException.class,ObjectOptimisticLockingFailureException.class})
 ResponseEntity<?> conflict(Exception e,HttpServletRequest request){
  // SQL messages can contain row values; the type is enough to tell a constraint from a lock conflict.
  LOGGER.warn("api_rejected status=409 type={} method={} path={}",e.getClass().getName(),request.getMethod(),request.getRequestURI());
  return ResponseEntity.status(409).body(Map.of("message","Dữ liệu trùng hoặc đã thay đổi. Vui lòng tải lại."));
 }
}
