package io.agentiam;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import java.io.IOException;
import java.util.List;
@Component public class RateLimitFilter extends OncePerRequestFilter {
 private static final DefaultRedisScript<Long> SCRIPT=new DefaultRedisScript<>("local n=redis.call('INCR',KEYS[1]); if n==1 then redis.call('EXPIRE',KEYS[1],60) end; return n",Long.class);
 private final StringRedisTemplate redis;
 RateLimitFilter(StringRedisTemplate redis){this.redis=redis;}
 @Override protected boolean shouldNotFilter(HttpServletRequest r){String p=r.getServletPath();return !p.startsWith("/api/v1/enrollment/")&&!p.equals("/api/v1/verify");}
 @Override protected void doFilterInternal(HttpServletRequest req,HttpServletResponse res,FilterChain chain)throws ServletException,IOException{
  boolean enroll=req.getServletPath().startsWith("/api/v1/enrollment/");Long count;
  try{count=redis.execute(SCRIPT,List.of("agentiam:limit:"+(enroll?"enrollment:":"verify:")+Crypto.hash(req.getRemoteAddr())));}catch(Exception e){res.sendError(503);return;}
  if(count==null){res.sendError(503);return;}if(count>(enroll?30:600)){res.setHeader("Retry-After","60");res.sendError(429);return;}chain.doFilter(req,res);
 }
}
