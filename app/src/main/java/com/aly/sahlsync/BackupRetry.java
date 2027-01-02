package com.aly.sahlsync;

import java.io.InterruptedIOException;
import java.net.*;
import java.util.concurrent.ThreadLocalRandom;

final class BackupRetry {
 static final int MAX_RETRIES=5;
 static final long MAX_RETRY_AFTER_MS=30_000L;
 static final long MAX_BACKOFF_MS=10_000L;

 interface RetryableCall<T> { T run()throws Exception; }
 interface Sleeper { void sleep(long millis)throws InterruptedException,InterruptedIOException; }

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
   if(error instanceof javax.net.ssl.SSLException
    &&!(error instanceof javax.net.ssl.SSLHandshakeException)
    &&!(error instanceof javax.net.ssl.SSLPeerUnverifiedException)
    &&!(error instanceof javax.net.ssl.SSLKeyException))return true;
  }
  return false;
 }

 static boolean isRetryable(Throwable error){
  if(error instanceof InterruptedIOException&&!(error instanceof SocketTimeoutException)&&!connectionFailure(error))
   return false;
  if(error instanceof CloudDrive.HttpError)return ((CloudDrive.HttpError)error).retryable;
  if(error instanceof Graph.HttpError){
   int s=((Graph.HttpError)error).status;
   return s==429||(s>=500&&s<=599);
  }
  if(error instanceof LanPeer.HttpError){
   int s=((LanPeer.HttpError)error).status;
   return s==429||(s>=500&&s<=599);
  }
  if(error instanceof CloudDrive.ConnectionInterrupted||error instanceof UploadSession.ConnectionFailure)
   return true;
  return connectionFailure(error);
 }

 static long retryDelayMillis(Throwable error,int attempt){
  String retryAfter=null;
  if(error instanceof CloudDrive.HttpError)retryAfter=((CloudDrive.HttpError)error).retryAfter;
  else if(error instanceof Graph.HttpError)retryAfter=((Graph.HttpError)error).retryAfter;
  long serverDelay=retryAfterMillis(retryAfter,System.currentTimeMillis());
  if(serverDelay>0)return Math.min(MAX_RETRY_AFTER_MS,serverDelay);
  long exp=Math.min(MAX_BACKOFF_MS,1000L<<Math.min(attempt,4));
  long jitter=ThreadLocalRandom.current().nextLong(0,251);
  return Math.min(MAX_BACKOFF_MS,exp+jitter);
 }

 static <T> T executeWithRetry(int maxAttempts,RetryableCall<T> call)throws Exception{
  return executeWithRetry(maxAttempts,call,BackupRetry::sleepCancellable);
 }

 static <T> T executeWithRetry(int maxAttempts,RetryableCall<T> call,Sleeper sleeper)throws Exception{
  int attempts=Math.max(1,maxAttempts);
  for(int attempt=0;;attempt++){
   BackupCancellation.check();
   try{
    return call.run();
   }catch(Exception error){
    BackupCancellation.check();
    if(attempt+1>=attempts||!isRetryable(error))throw error;
    long delay=retryDelayMillis(error,attempt);
    if(delay>0)sleeper.sleep(delay);
   }
  }
 }

 static void sleepCancellable(long millis)throws InterruptedException,InterruptedIOException{
  long remaining=millis;
  while(remaining>0){
   BackupCancellation.check();
   long slice=Math.min(200L,remaining);
   Thread.sleep(slice);
   remaining-=slice;
  }
 }
}
