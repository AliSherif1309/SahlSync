package com.aly.sahlsync;

import org.junit.Test;
import static org.junit.Assert.*;

public class FolderChangedReceiverTest {
 @Test public void matchesOnlyTheSameAuthorityAndExactDecodedTreeId(){
  FolderChangedReceiver.Tree changed=FolderChangedReceiver.Tree.parse("content://com.android.externalstorage.documents/tree/primary%3ASahl%2FTasks");
  assertNotNull(changed);
  assertEquals(changed,FolderChangedReceiver.Tree.parse("content://com.android.externalstorage.documents/tree/primary%3aSahl%2fTasks"));
  assertNotEquals(changed,FolderChangedReceiver.Tree.parse("content://other.documents/tree/primary%3ASahl%2FTasks"));
  assertNotEquals(changed,FolderChangedReceiver.Tree.parse("content://com.android.externalstorage.documents/tree/primary%3ASahl"));
  assertNotEquals(changed,FolderChangedReceiver.Tree.parse("content://com.android.externalstorage.documents/tree/primary%3ASahl%2Ftasks"));
 }

 @Test public void refusesMalformedAndNonTreeUris(){
  for(String value:new String[]{null,"file://storage/tree/tasks","content:///tree/tasks","content://provider/tree/",
   "content://provider/document/tasks","content://provider/tree/tasks/document/tasks","content://provider/tree/tasks/",
   "content://user@provider/tree/tasks","content://provider/tree/tasks?q=x","content://provider/tree/%ZZ",
   "content://provider/tree/%00","content://provider/tree/%ff"}){
   assertNull(value,FolderChangedReceiver.Tree.parse(value));
  }
 }

 @Test public void debouncesQueuedChangesAndKeepsOneFollowUpForLateEdits(){
  FolderChangeWork.Generation batch=new FolderChangeWork.Generation(0,0,0).changed().changed();
  assertEquals(1,batch.pending);
  assertEquals(2,batch.dirty);
  FolderChangeWork.Generation running=batch.begin(1);
  assertEquals(0,running.pending);
  assertFalse(running.needsFollowUp(2));
  FolderChangeWork.Generation late=running.changed().changed().complete(2);
  assertTrue(late.needsFollowUp(2));
  assertEquals(3,late.pending);
  assertFalse(late.alreadyCovered(3));
  FolderChangeWork.Generation finished=late.begin(3).complete(4);
  assertTrue(finished.alreadyCovered(3));
  assertFalse(finished.alreadyCovered(0));
  assertFalse(finished.needsFollowUp(4));
 }

 @Test public void successfulManualRunCanCoverADebouncedRequest(){
  FolderChangeWork.Generation covered=new FolderChangeWork.Generation(0,0,0).changed().complete(1);
  assertTrue(covered.begin(1).alreadyCovered(1));
  assertFalse(covered.changed().alreadyCovered(1));
 }
}
