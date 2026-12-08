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
   Files.write(new File(record,"info.json").toPath(),new JSONObject().put("path",i==0?"other":"same")
    .put("side","phone").put("savedAt",i).put("hash","hash").toString().getBytes(StandardCharsets.UTF_8));
  }
  LanVersions versions=new LanVersions(folder);versions.prune();
  assertEquals(11,versions.list().size());
  assertEquals(13,versions.list().get(0).savedAt);
  assertTrue(versions.list().stream().anyMatch(v->v.path.equals("other")));
 }
 private static final class RecoveryFile extends androidx.documentfile.provider.DocumentFile {
  final String name;final long modified;boolean deleted;
  RecoveryFile(String name,long modified){super(null);this.name=name;this.modified=modified;}
  public android.net.Uri getUri(){return null;}
  public String getName(){return name;}
  public String getType(){return "application/octet-stream";}
  public boolean isDirectory(){return false;}public boolean isFile(){return true;}public boolean isVirtual(){return false;}
  public long lastModified(){return modified;}public long length(){return 1;}
  public boolean canRead(){return true;}public boolean canWrite(){return true;}
  public boolean delete(){deleted=true;return true;}public boolean exists(){return !deleted;}
  public androidx.documentfile.provider.DocumentFile createFile(String mime,String name){throw new UnsupportedOperationException();}
  public androidx.documentfile.provider.DocumentFile createDirectory(String name){throw new UnsupportedOperationException();}
  public androidx.documentfile.provider.DocumentFile[] listFiles(){return new androidx.documentfile.provider.DocumentFile[0];}
  public boolean renameTo(String name){return false;}
 }
 @Test public void prunesOldestRecoveryCopiesPerFileAndLeavesUserFiles(){
  List<RecoveryFile> files=new ArrayList<>();
  for(int i=0;i<13;i++)files.add(new RecoveryFile("sahl-sync-previous-"+UUID.randomUUID()+"-a.txt",i+1));
  RecoveryFile other=new RecoveryFile("sahl-sync-previous-"+UUID.randomUUID()+"-b.txt",1);
  RecoveryFile user=new RecoveryFile("sahl-sync-previous-my-notes",1);
  files.add(other);files.add(user);
  FolderSync.maintainRecovery(files.toArray(new androidx.documentfile.provider.DocumentFile[0]));
  assertTrue(files.get(0).deleted);assertTrue(files.get(2).deleted);assertFalse(files.get(3).deleted);
  assertFalse(other.deleted);assertFalse(user.deleted);
 }
 @Test public void appListInputIsBoundedBeforeJsonParsing()throws Exception{
  try{PhoneData.readAppListText(new ByteArrayInputStream(new byte[PhoneData.MAX_APP_LIST_BYTES+1]));fail();}
  catch(IOException expected){}
  assertEquals("{}",PhoneData.readAppListText(new ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8))));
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
