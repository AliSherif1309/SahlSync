package com.aly.sahlsync;

import java.net.*;

final class BackupRetry {
 static final int MAX_RETRIES=3;

 static boolean transientAuthCode(String code){
  return "device_network_not_available".equals(code)
   ||"no_network_connection".equals(code)
   ||"no_network_connection_power_optimization".equals(code)
   ||"io_error".equals(code)
   ||"temporarily_unavailable".equals(code)
   ||"server_error".equals(code);
 }

 static long retryAfterMillis(String value,long now){
  if(value==null||value.trim().isEmpty())return 0;
  try{
   String delay=value.trim();
   if(delay.matches("[0-9]+"))return Math.multiplyExact(Long.parseLong(delay),1000L);
   return Math.max(0,java.time.ZonedDateTime.parse(delay,java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
    .toInstant().toEpochMilli()-now);
  }catch(java.time.DateTimeException|ArithmeticException|NumberFormatException invalid){return 0;}
 }

 static boolean connectionFailure(Throwable error){
  for(int depth=0;error!=null&&depth<8;depth++,error=error.getCause()){
   if(error instanceof UnknownHostException||error instanceof SocketTimeoutException
    ||error instanceof SocketException||error instanceof java.io.EOFException)return true;
  }
  return false;
 }
}
