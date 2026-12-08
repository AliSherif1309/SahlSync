package com.aly.sahlsync;

import java.io.IOException;
import java.net.*;
import javax.net.ssl.SSLHandshakeException;
import org.junit.Test;
import static org.junit.Assert.*;

public class LanRetryTest {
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
}
