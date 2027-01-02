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

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner.class)
@org.robolectric.annotation.Config(sdk=34)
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
  File damaged=new File(folder,UUID.randomUUID().toString());assertTrue(damaged.mkdir());
  Files.write(new File(damaged,"content").toPath(),new byte[]{1});
  Files.write(new File(damaged,"info.json").toPath(),"invalid".getBytes(StandardCharsets.UTF_8));
  LanVersions versions=new LanVersions(folder);versions.prune();
  assertTrue(new File(damaged,"content").isFile());
  assertEquals(11,versions.list().size());
  assertEquals(13,versions.list().get(0).savedAt);
  assertTrue(versions.list().stream().anyMatch(v->v.path.equals("other")));
 }
 @Test public void prunesOldestRecoveryCopiesPerFileAndLeavesUserFiles()throws Exception{
  File folder=Files.createTempDirectory("recovery-files").toFile();
  List<androidx.documentfile.provider.DocumentFile> files=new ArrayList<>();
  for(int i=0;i<13;i++){
   File file=new File(folder,"sahl-sync-previous-"+UUID.randomUUID()+"-a.txt");
   Files.write(file.toPath(),new byte[]{1});assertTrue(file.setLastModified((i+1)*1000));
   files.add(androidx.documentfile.provider.DocumentFile.fromFile(file));
  }
  File other=new File(folder,"sahl-sync-previous-"+UUID.randomUUID()+"-b.txt");Files.write(other.toPath(),new byte[]{1});
  File user=new File(folder,"sahl-sync-previous-my-notes");Files.write(user.toPath(),new byte[]{1});
  files.add(androidx.documentfile.provider.DocumentFile.fromFile(other));files.add(androidx.documentfile.provider.DocumentFile.fromFile(user));
  FolderSync.maintainRecovery(files.toArray(new androidx.documentfile.provider.DocumentFile[0]));
  assertFalse(files.get(0).exists());assertFalse(files.get(2).exists());assertTrue(files.get(3).exists());
  assertTrue(other.exists());assertTrue(user.exists());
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
 @Test public void smallFileRehashFastPathSkipsOnlySafeUnchangedFiles(){
  long now=1_700_000_000_000L;
  assertFalse(FolderSync.needsSmallFileRehash(3L*1024*1024,now,now,now));
  assertTrue(FolderSync.needsSmallFileRehash(1024,0,now,now));
  assertTrue(FolderSync.needsSmallFileRehash(1024,now-2_000L,now,now));
  assertFalse(FolderSync.needsSmallFileRehash(1024,now-10_000L,now,now));
  assertTrue(FolderSync.needsSmallFileRehash(1024,now-30_000L,0,now));
  assertFalse(FolderSync.needsSmallFileRehash(1024,now-120_000L,0,now));
 }
 @Test public void storeReceiptMapAndIncrementalLanStatePersistWithoutWiping()throws Exception{
  android.content.Context context=org.robolectric.RuntimeEnvironment.getApplication();
  Store.receipt(context,"p1","a.txt","a.txt",new VersionedBackup.Receipt("id1","t1","hash1",12,"fp1"),555L);
  Map<String,JSONObject> map=Store.receiptMap(context,"p1");
  assertEquals(1,map.size());
  assertEquals("id1",map.get("a.txt").getString("id"));
  assertTrue(map.get("a.txt").getLong("syncedAt")>0);
  assertTrue(Store.lastPairSync(context,"p1")>0);

  Map<String,Store.LanFileState> initial=new HashMap<>();
  initial.put("keep.txt",new Store.LanFileState("lh1","10:20","h1"));
  Store.saveLanState(context,"lan-k",initial);
  Map<String,Store.LanFileState> delta=new HashMap<>();
  delta.put("new.txt",new Store.LanFileState("lh2","30:40","h2"));
  Store.upsertLanStateBatch(context,"lan-k",delta);
  Map<String,Store.LanFileState> loaded=Store.lanState(context,"lan-k");
  assertEquals(2,loaded.size());
  assertEquals("lh1",loaded.get("keep.txt").lastHash);
  assertEquals("h2",loaded.get("new.txt").hash);
 }
}
