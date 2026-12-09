package com.aly.sahlsync;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class SyncHealthCheckTest {
 @Test public void uploadAcceptsReadOnlyGrant() {
  assertEquals(SyncHealthCheck.GrantStatus.OK,
   SyncHealthCheck.folderGrant(SyncDirection.UPLOAD,true,false,true));
 }
 @Test public void downloadAndTwoWayRequireWriteGrant() {
  for (SyncDirection direction : new SyncDirection[]{SyncDirection.DOWNLOAD,SyncDirection.NEWEST})
   assertEquals(SyncHealthCheck.GrantStatus.MISSING_WRITE,
    SyncHealthCheck.folderGrant(direction,true,false,true));
 }
 @Test public void revokedAndStaleFoldersAreFlagged() {
  assertEquals(SyncHealthCheck.GrantStatus.MISSING_READ,
   SyncHealthCheck.folderGrant(SyncDirection.UPLOAD,false,false,false));
  assertEquals(SyncHealthCheck.GrantStatus.UNAVAILABLE,
   SyncHealthCheck.folderGrant(SyncDirection.NEWEST,true,true,false));
 }
}
