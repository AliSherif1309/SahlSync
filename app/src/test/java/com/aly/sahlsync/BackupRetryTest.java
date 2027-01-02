package com.aly.sahlsync;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class BackupRetryTest {
 @Test public void authNetworkErrorsRetryWithoutAskingForSignIn(){
  assertTrue(BackupRetry.transientAuthCode("device_network_not_available"));
  assertTrue(BackupRetry.transientAuthCode("no_network_connection_power_optimization"));
  assertTrue(BackupRetry.transientAuthCode("io_error"));
  assertFalse(BackupRetry.transientAuthCode("interaction_required"));
  assertFalse(BackupRetry.transientAuthCode(null));
 }
 @Test public void wrappedNetworkErrorsRetryButUnrelatedIoDoesNot(){
  assertTrue(BackupRetry.connectionFailure(new IOException(new UnknownHostException())));
  assertFalse(BackupRetry.connectionFailure(new IOException("Disk full")));
 }
 @Test public void executeWithRetryHandlesTransientAndNonRetryableErrors()throws Exception{
  List<Long> sleeps=new ArrayList<>();
  int[] calls={0};
  String ok=BackupRetry.executeWithRetry(3,()->{
   calls[0]++;
   if(calls[0]==1)throw new CloudDrive.HttpError("Drive",429,"2");
   if(calls[0]==2)throw new SocketTimeoutException("timeout");
   return "done";
  },sleeps::add);
  assertEquals("done",ok);
  assertEquals(3,calls[0]);
  assertEquals(2,sleeps.size());
  assertEquals(2000L,(long)sleeps.get(0));

  calls[0]=0;
  try{
   BackupRetry.executeWithRetry(3,()->{
    calls[0]++;
    throw new CloudDrive.HttpError("Drive",404,null);
   },sleeps::add);
   fail("404 must not retry");
  }catch(CloudDrive.HttpError expected){
   assertEquals(404,expected.status);
   assertEquals(1,calls[0]);
  }
 }
 @Test public void executeWithRetryStopsImmediatelyWhenCancelled()throws Exception{
  int[] calls={0};
  BackupCancellation.bind(()->true);
  try{
   BackupRetry.executeWithRetry(3,()->{
    calls[0]++;
    return "never";
   },ms->{});
   fail("Cancelled retry must throw");
  }catch(InterruptedIOException expected){
   assertEquals(0,calls[0]);
  }finally{
   BackupCancellation.clear();
  }
 }
}
