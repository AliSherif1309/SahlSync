package com.aly.sahlsync;

import org.junit.Test;
import static org.junit.Assert.*;

public class GoogleDriveTest {
 @Test public void escapesSingleQuotesAndBackslashesInDriveQueries(){
  assertEquals("My Folder",GoogleDriveDrive.escapeQuery("My Folder"));
  assertEquals("Ali\\'s Photos",GoogleDriveDrive.escapeQuery("Ali's Photos"));
  assertEquals("a\\\\b\\'c",GoogleDriveDrive.escapeQuery("a\\b'c"));
 }

 @Test public void parsesResumableRangeHeaders(){
  assertEquals(0L,GoogleDriveDrive.parseRangeNextOffset(null));
  assertEquals(0L,GoogleDriveDrive.parseRangeNextOffset(""));
  assertEquals(1L,GoogleDriveDrive.parseRangeNextOffset("bytes=0-0"));
  assertEquals(5242880L,GoogleDriveDrive.parseRangeNextOffset("bytes=0-5242879"));
  assertEquals(0L,GoogleDriveDrive.parseRangeNextOffset("invalid"));
 }
 @Test public void rejectsChangedMissingOrTrashedVersions()throws Exception{
  GoogleDriveDrive.requireVersion("25","25",false);
  for(String expected:new String[]{"24","",null}){
   try{GoogleDriveDrive.requireVersion(expected,"25",false);fail();}
   catch(CloudDrive.HttpError conflict){assertEquals(412,conflict.status);assertTrue(conflict.conflict);}
  }
  try{GoogleDriveDrive.requireVersion("25","25",true);fail();}
  catch(CloudDrive.HttpError expected){assertTrue(expected.conflict);}
 }

 @Test public void chunkWithNoRangeQueriesStatusAndUsesOnlyConfirmedBytes()throws Exception{
  int[] probes={0};
  GoogleDriveDrive.SessionStatus status=GoogleDriveDrive.recoverChunkStatus(null,100,()->{
   probes[0]++;
   return new GoogleDriveDrive.SessionStatus(GoogleDriveDrive.confirmedOffset("bytes=0-14",100),null);
  });
  assertEquals(15,status.offset);
  assertEquals(1,probes[0]);
  assertEquals(0,GoogleDriveDrive.confirmedOffset(null,100));
  assertEquals(50,GoogleDriveDrive.recoverChunkStatus("bytes=0-49",100,()->{
   throw new AssertionError("Known range should not query again");
  }).offset);
  for(String bad:new String[]{"garbled","bytes=1-9","bytes=0-99","bytes=0-9223372036854775807"}){
   try{GoogleDriveDrive.confirmedOffset(bad,100);fail();}
   catch(java.io.IOException expected){}
  }
 }

 @Test public void identifiesRateLimit403Errors(){
  assertTrue(GoogleDriveDrive.isRateLimit403("{\"error\":{\"errors\":[{\"reason\":\"userRateLimitExceeded\"}]}}"));
  assertTrue(GoogleDriveDrive.isRateLimit403("{\"error\":{\"errors\":[{\"reason\":\"rateLimitExceeded\"}]}}"));
  assertTrue(GoogleDriveDrive.isRateLimit403("{\"error\":{\"errors\":[{\"reason\":\"sharingRateLimitExceeded\"}]}}"));
  assertTrue(GoogleDriveDrive.isRateLimit403("{\"error\":{\"errors\":[{\"reason\":\"backendError\"}]}}"));
  assertFalse(GoogleDriveDrive.isRateLimit403("{\"error\":{\"errors\":[{\"reason\":\"forbidden\"}]}}"));
  assertFalse(GoogleDriveDrive.isRateLimit403(""));
  assertFalse(GoogleDriveDrive.isRateLimit403(null));
 }
}
