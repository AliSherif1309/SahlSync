package com.aly.sahlsync;

import org.junit.Test;
import static org.junit.Assert.*;
import static com.aly.sahlsync.LanFolderSync.Action.*;
import static com.aly.sahlsync.LanFolderSync.Mode.*;

public class LanFolderSyncTest {
 @Test public void copiesMissingFilesOnlyInTheSelectedDirection(){
  assertEquals(SEND,LanFolderSync.action(TWO_WAY,"a","",0,0));
  assertEquals(RECEIVE,LanFolderSync.action(TWO_WAY,"","a",0,0));
  assertEquals(SKIP,LanFolderSync.action(SEND_ONLY,"","a",0,0));
  assertEquals(SKIP,LanFolderSync.action(RECEIVE_ONLY,"a","",0,0));
 }

 @Test public void transfersNewestAndRespectsOneWayModes(){
  assertEquals(SEND,LanFolderSync.action(TWO_WAY,"a","b",2,1));
  assertEquals(RECEIVE,LanFolderSync.action(TWO_WAY,"a","b",1,2));
  assertEquals(SEND,LanFolderSync.action(SEND_ONLY,"a","b",2,1));
  assertEquals(RECEIVE,LanFolderSync.action(RECEIVE_ONLY,"a","b",1,2));
  assertEquals(SKIP,LanFolderSync.action(RECEIVE_ONLY,"a","b",2,1));
  assertEquals(SKIP,LanFolderSync.action(SEND_ONLY,"a","b",1,2));
  assertEquals(UNCHANGED,LanFolderSync.action(TWO_WAY,"a","a",1,2));
 }

 @Test public void preservesBothCopiesIfTimeCannotDecide(){
  assertEquals(CONFLICT,LanFolderSync.action(TWO_WAY,"a","b",1,1));
  assertEquals(CONFLICT,LanFolderSync.action(TWO_WAY,"a","b",0,2));
 }
 @Test public void incompleteInventorySuppressesBothDeletionsAndStillAllowsTransfers(){
  assertEquals(DELETE_PC,LanFolderSync.plan(TWO_WAY,"","a",0,1,"a",true,false));
  assertEquals(DELETE_PHONE,LanFolderSync.plan(TWO_WAY,"a","",1,0,"a",true,false));
  boolean complete=LanFolderSync.inventoryComplete(0,1,false);
  assertFalse(complete);
  assertFalse(LanFolderSync.inventoryComplete(1,0,false));
  assertFalse(LanFolderSync.inventoryComplete(0,0,true));
  assertTrue(LanFolderSync.inventoryComplete(0,0,false));
  // Direction-skipped files must not be passed as phoneSkipped (scanSkipped stays 0).
  int scanSkipped=0;
  int directionSkipped=5;
  assertTrue(directionSkipped>0&&LanFolderSync.inventoryComplete(scanSkipped,0,false));
  assertEquals(RECEIVE,LanFolderSync.plan(TWO_WAY,"","a",0,1,"a",complete,false));
  assertEquals(SEND,LanFolderSync.plan(TWO_WAY,"a","",1,0,"a",complete,false));
  assertEquals(SKIP,LanFolderSync.plan(TWO_WAY,"","a",0,1,"a",complete,true));
 }

 @Test public void needsPhoneHashSkipsGuaranteedSkipsAndConflicts(){
  // Phone-only files
  assertFalse(LanFolderSync.needsPhoneHash(RECEIVE_ONLY,false,100,-1,5,0));
  assertTrue(LanFolderSync.needsPhoneHash(SEND_ONLY,false,100,-1,5,0));
  assertTrue(LanFolderSync.needsPhoneHash(TWO_WAY,false,100,-1,5,0));

  // Same size -> hash needed to confirm UNCHANGED
  assertTrue(LanFolderSync.needsPhoneHash(RECEIVE_ONLY,true,100,100,5,1));
  assertTrue(LanFolderSync.needsPhoneHash(SEND_ONLY,true,100,100,1,5));
  assertTrue(LanFolderSync.needsPhoneHash(TWO_WAY,true,100,100,1,1));

  // Different size + tie/unknown mtime -> guaranteed CONFLICT, no hash needed
  assertFalse(LanFolderSync.needsPhoneHash(TWO_WAY,true,100,200,5,5));
  assertFalse(LanFolderSync.needsPhoneHash(TWO_WAY,true,100,200,0,5));
  assertFalse(LanFolderSync.needsPhoneHash(TWO_WAY,true,100,200,5,0));

  // Different size + one-way guaranteed SKIP
  assertFalse(LanFolderSync.needsPhoneHash(RECEIVE_ONLY,true,100,200,5,1));
  assertFalse(LanFolderSync.needsPhoneHash(SEND_ONLY,true,100,200,1,5));

  // Different size + will actually transfer -> hash needed
  assertTrue(LanFolderSync.needsPhoneHash(RECEIVE_ONLY,true,100,200,1,5));
  assertTrue(LanFolderSync.needsPhoneHash(SEND_ONLY,true,100,200,5,1));
  assertTrue(LanFolderSync.needsPhoneHash(TWO_WAY,true,100,200,5,1));
  assertTrue(LanFolderSync.needsPhoneHash(TWO_WAY,true,100,200,1,5));
 }

 @Test public void remappingClearsThePreviousBaselineAndRotatesTheArchiveKey(){
  LanPairs.Pair pair=new LanPairs.Pair("pair","Pair");
  pair.tree="old";pair.code="SAHL1 address legacy token";pair.legacyArchive=true;
  pair.lastCompleted=5;pair.result="done";pair.autoMinutes=15;
  java.util.List<String> cleared=new java.util.ArrayList<>();
  pair.remap("new",cleared::add);
  assertEquals(java.util.Collections.singletonList("legacy"),cleared);
  assertFalse(pair.legacyArchive);
  assertEquals("new",pair.tree);
  assertEquals(0,pair.lastCompleted);
  assertEquals("",pair.result);
  assertEquals(15,pair.autoMinutes);
  String key=pair.archiveKey;
  assertFalse(key.isEmpty());
  pair.remap("new",cleared::add);
  assertEquals(key,cleared.get(1));
  assertNotEquals(key,pair.archiveKey);
 }
}
