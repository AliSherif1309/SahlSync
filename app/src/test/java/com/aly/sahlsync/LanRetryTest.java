package com.aly.sahlsync;

import java.io.IOException;
import java.net.*;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLHandshakeException;
import org.junit.Test;
import static org.junit.Assert.*;

public class LanRetryTest {
 private static String code(String ip){
  return "SAHL1 "+ip+":8765 "+"0123456789abcdef".repeat(4)+" "+"fedcba9876543210".repeat(4);
 }

 @Test public void retriesTransportTimeoutAndServerFailuresWithinTheAttemptLimit(){
  assertTrue(LanRunner.retryable(new SocketTimeoutException(),0));
  assertTrue(LanRunner.retryable(new ConnectException(),1));
  assertTrue(LanRunner.retryable(new UnknownHostException(),2));
  assertTrue(LanRunner.retryable(new java.io.EOFException(),1));
  assertTrue(LanRunner.retryable(new LanPeer.HttpError(503),1));
  assertTrue(LanRunner.retryable(new LanPeer.HttpError(429),1));
  assertFalse(LanRunner.retryable(new LanPeer.HttpError(503),BackupRetry.MAX_RETRIES));
 }

 @Test public void permissionsPairingAndConflictsAreTerminal(){
  assertFalse(LanRunner.retryable(new SecurityException(),0));
  assertFalse(LanRunner.retryable(new IllegalArgumentException(),0));
  assertFalse(LanRunner.retryable(new SSLHandshakeException("pin mismatch"),0));
  assertFalse(LanRunner.retryable(new LanPeer.HttpError(403),0));
  assertFalse(LanRunner.retryable(new LanPeer.Changed(),0));
  assertFalse(LanRunner.retryable(new IOException("Folder unavailable"),0));
 }

 @Test public void connectionFailureMatchesGenericSslExceptionButNotHandshakeFailure(){
  assertTrue(BackupRetry.connectionFailure(new SSLException("Read error: ssl=0x0")));
  assertFalse(BackupRetry.connectionFailure(new SSLHandshakeException("pin mismatch")));
 }

 @Test public void reconnectRecoversInPlaceWhenDiscoveryReturnsSameIp()throws Exception{
  String initial=code("192.168.1.10");
  LanPeer peer=new LanPeer(initial);
  List<String> changes=new ArrayList<>();
  peer.sleeper=ms->{};
  peer.discoverer=c->initial;
  peer.onEndpointChanged(changes::add);
  AtomicInteger calls=new AtomicInteger();
  String result=peer.executeWithReconnect(()->{
   if(calls.incrementAndGet()<=3)throw new ConnectException("dropped");
   return "ok";
  });
  assertEquals("ok",result);
  assertEquals(initial,peer.currentCode());
  assertTrue(changes.isEmpty());
 }

 @Test public void reconnectRecoversInPlaceWhenDiscoveryReturnsNewIp()throws Exception{
  String initial=code("192.168.1.10");
  String moved=code("192.168.1.42");
  LanPeer peer=new LanPeer(initial);
  List<String> changes=new ArrayList<>();
  peer.sleeper=ms->{};
  peer.discoverer=c->moved;
  peer.onEndpointChanged(changes::add);
  AtomicInteger calls=new AtomicInteger();
  String result=peer.executeWithReconnect(()->{
   if(calls.incrementAndGet()<=3)throw new SocketTimeoutException("moved");
   return "ok";
  });
  assertEquals("ok",result);
  assertEquals(moved,peer.currentCode());
  assertEquals(java.util.Collections.singletonList(moved),changes);
 }

 @Test public void reconnectRecoversViaPingWhenDiscoveryReturnsNull()throws Exception{
  String initial=code("192.168.1.10");
  LanPeer peer=new LanPeer(initial);
  peer.sleeper=ms->{};
  peer.discoverer=c->null;
  AtomicInteger pings=new AtomicInteger();
  peer.pingCheck=pings::incrementAndGet;
  AtomicInteger calls=new AtomicInteger();
  String result=peer.executeWithReconnect(()->{
   if(calls.incrementAndGet()<=3)throw new ConnectException("transient");
   return "ok";
  });
  assertEquals("ok",result);
  assertEquals(1,pings.get());
 }

 @Test public void reconnectDoesNotRetryHandshakeOrChangedErrors()throws Exception{
  LanPeer peer=new LanPeer(code("192.168.1.10"));
  peer.sleeper=ms->{};
  AtomicInteger discoveries=new AtomicInteger();
  peer.discoverer=c->{discoveries.incrementAndGet();return null;};
  try{
   peer.executeWithReconnect(()->{throw new SSLHandshakeException("pin mismatch");});
   fail("Expected SSLHandshakeException");
  }catch(SSLHandshakeException expected){}
  try{
   peer.executeWithReconnect(()->{throw new LanPeer.Changed();});
   fail("Expected LanPeer.Changed");
  }catch(LanPeer.Changed expected){}
  assertEquals(0,discoveries.get());
 }
}
