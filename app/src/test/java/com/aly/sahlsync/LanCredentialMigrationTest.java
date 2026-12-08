package com.aly.sahlsync;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.File;
import java.nio.file.Files;
import javax.crypto.KeyGenerator;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class LanCredentialMigrationTest {
 @Test public void migratesAllPairsAndKeepsLegacyPairWorking()throws Exception{
  Context context=RuntimeEnvironment.getApplication();
  SharedPreferences prefs=context.getSharedPreferences("migration-test",0);prefs.edit().clear().commit();
  String code="host 123 fingerprint secret";
  prefs.edit().putString("folderPairs",new JSONArray().put(new JSONObject().put("id","id").put("name","PC")
   .put("code",code).put("tree","content://tree").put("legacyArchive",true)).toString()).putString("code",code).commit();
  File file=new File(Files.createTempDirectory("credentials").toFile(),"pairs.enc");
  KeyGenerator keys=KeyGenerator.getInstance("AES");keys.init(256);
  LanPairs.Codec codec=LanPairs.credentialCodec(keys.generateKey());
  LanPairs pairs=new LanPairs(prefs,file,codec);
  assertEquals(code,pairs.get("id").code);
  assertTrue(pairs.get("id").legacyArchive);assertTrue(pairs.get("id").ready());
  assertFalse(prefs.contains("folderPairs"));assertFalse(prefs.contains("code"));
  assertFalse(new String(Files.readAllBytes(file.toPath()),java.nio.charset.StandardCharsets.ISO_8859_1).contains(code));
  assertEquals(code,new LanPairs(prefs,file,codec).get("id").code);
 }
 @Test public void failedEncryptionPreservesPlaintextForRetry()throws Exception{
  Context context=RuntimeEnvironment.getApplication();SharedPreferences prefs=context.getSharedPreferences("failed-migration",0);
  prefs.edit().clear().putString("code","legacy-secret").putString("tree","content://tree").commit();
  File file=new File(Files.createTempDirectory("credentials-failure").toFile(),"pairs.enc");
  LanPairs.Codec broken=new LanPairs.Codec(){public byte[] encrypt(byte[] b)throws Exception{throw new java.io.IOException();}public byte[] decrypt(byte[] b){return b;}};
  try{new LanPairs(prefs,file,broken).list();fail();}catch(org.json.JSONException expected){}
  assertEquals("legacy-secret",prefs.getString("code",""));assertFalse(file.exists());
 }
}
