package com.aly.sahlsync;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.zip.*;
import javax.crypto.KeyGenerator;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class BackgroundSafetyTest {
 private byte[] zip(int count,int size)throws Exception{
  ByteArrayOutputStream bytes=new ByteArrayOutputStream();
  try(ZipOutputStream out=new ZipOutputStream(bytes)){
   for(int i=0;i<count;i++){out.putNextEntry(new ZipEntry("data/"+i));out.write(new byte[size]);out.closeEntry();}
  }
  return bytes.toByteArray();
 }
 private void rejects(byte[] zip,int count,long entry,long total)throws Exception{
  File folder=Files.createTempDirectory("restore-test").toFile();
  try{
   PhoneData.unzip(new ByteArrayInputStream(zip),folder,count,entry,total);
   fail("Unsafe archive accepted");
  }catch(IOException expected){assertNotNull(expected.getMessage());}
 }
 @Test public void boundsActualInflatedBytesAndEntries()throws Exception{
  rejects(zip(3,1),2,10,10);
  rejects(zip(1,100000),2,100,200000);
  rejects(zip(2,60),2,100,100);
  File folder=Files.createTempDirectory("valid-restore").toFile();
  PhoneData.unzip(new ByteArrayInputStream(zip(2,50)),folder,2,50,100);
  assertEquals(50,new File(folder,"data/0").length());
 }
 @Test public void rejectsTraversalAndOversizedJsonLines()throws Exception{
  ByteArrayOutputStream bytes=new ByteArrayOutputStream();
  try(ZipOutputStream out=new ZipOutputStream(bytes)){out.putNextEntry(new ZipEntry("../escape"));out.write(1);out.closeEntry();}
  rejects(bytes.toByteArray(),10,100,100);
  try{PhoneData.boundedLine(new StringReader("x".repeat(PhoneData.MAX_LINE_CHARS+1)));fail();}
  catch(IOException expected){}
 }
 @Test public void keepsNewestVersionsPerPath()throws Exception{
  File folder=Files.createTempDirectory("versions-test").toFile();
  for(int i=0;i<14;i++){
   File record=new File(folder,UUID.randomUUID().toString());assertTrue(record.mkdir());
   Files.write(new File(record,"content").toPath(),new byte[]{1});
   Files.writeString(new File(record,"info.json").toPath(),new JSONObject().put("path",i==0?"other":"same")
    .put("side","phone").put("savedAt",i).put("hash","hash").toString());
  }
  LanVersions versions=new LanVersions(folder);versions.prune();
  assertEquals(11,versions.list().size());
  assertEquals(13,versions.list().get(0).savedAt);
  assertTrue(versions.list().stream().anyMatch(v->v.path.equals("other")));
 }
 @Test public void credentialsUseAuthenticatedEncryptionWithFreshIv()throws Exception{
  KeyGenerator keys=KeyGenerator.getInstance("AES");keys.init(256);
  LanPairs.Codec codec=LanPairs.credentialCodec(keys.generateKey());
  byte[] plain="sahl-pair-code bearer-token".getBytes(StandardCharsets.UTF_8);
  byte[] first=codec.encrypt(plain),second=codec.encrypt(plain);
  assertFalse(Arrays.equals(first,second));assertArrayEquals(plain,codec.decrypt(first));
  first[first.length-1]^=1;
  try{codec.decrypt(first);fail("Tampered credentials accepted");}catch(javax.crypto.AEADBadTagException expected){}
 }
 @Test public void onlyGeneratedStagingNamesAreEligible(){
  long now=System.currentTimeMillis();String uuid=UUID.randomUUID().toString();
  assertTrue(FolderSync.staleStage("sahl-sync-staging-"+uuid,now-FolderSync.TEMP_MAX_AGE-1,now));
  assertFalse(FolderSync.staleStage("sahl-sync-staging-my-document",1,now));
  assertFalse(FolderSync.staleStage("sahl-sync-staging-"+uuid,now,now));
  assertFalse(FolderSync.staleStage("sahl-sync-staging-"+uuid,0,now));
  assertEquals("file.txt",FolderSync.recoveryName("sahl-sync-previous-"+uuid+"-file.txt"));
  assertNull(FolderSync.recoveryName("sahl-sync-previous-user-file.txt"));
 }
}
