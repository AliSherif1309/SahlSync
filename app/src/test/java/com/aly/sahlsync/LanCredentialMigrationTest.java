package com.aly.sahlsync;

import android.content.Context;
import android.content.SharedPreferences;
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
  KeyGenerator keys=KeyGenerator.getInstance("AES");keys.init(256);
  LanPairs.Codec codec=LanPairs.credentialCodec(keys.generateKey());
  LanPairs pairs=new LanPairs(prefs,codec);
  assertEquals(code,pairs.get("id").code);
  assertTrue(pairs.get("id").legacyArchive);assertTrue(pairs.get("id").ready());
  assertFalse(prefs.contains("folderPairs"));assertFalse(prefs.contains("code"));
  assertFalse(prefs.getString("folderPairsEncrypted","").contains(code));
  assertEquals(code,new LanPairs(prefs,codec).get("id").code);
 }
 @Test public void migratesLegacySinglePairWithoutLosingArchiveIdentity()throws Exception{
  Context context=RuntimeEnvironment.getApplication();SharedPreferences prefs=context.getSharedPreferences("single-migration",0);
  prefs.edit().clear().putString("code","host 123 fingerprint secret").putString("tree","content://tree").commit();
  KeyGenerator keys=KeyGenerator.getInstance("AES");keys.init(256);
  LanPairs pairs=new LanPairs(prefs,LanPairs.credentialCodec(keys.generateKey()));
  LanPairs.Pair pair=pairs.list().get(0);
  assertTrue(pair.ready());assertTrue(pair.legacyArchive);
  assertEquals("fingerprint",LanRunner.archiveKey(pair,"fingerprint"));assertFalse(prefs.contains("code"));
  assertEquals(pair.id,pairs.list().get(0).id);
 }
 @Test public void authenticationFailureNeverFallsBackToPlaintext()throws Exception{
  Context context=RuntimeEnvironment.getApplication();SharedPreferences prefs=context.getSharedPreferences("corrupt-migration",0);
  KeyGenerator keys=KeyGenerator.getInstance("AES");keys.init(256);LanPairs.Codec codec=LanPairs.credentialCodec(keys.generateKey());
  byte[] encrypted=codec.encrypt("[]".getBytes(java.nio.charset.StandardCharsets.UTF_8));encrypted[encrypted.length-1]^=1;
  String value=java.util.Base64.getEncoder().encodeToString(encrypted);
  prefs.edit().clear().putString("folderPairsEncrypted",value).putString("code","old-secret").commit();
  try{new LanPairs(prefs,codec).list();fail();}catch(org.json.JSONException expected){}
  assertEquals(value,prefs.getString("folderPairsEncrypted",""));assertEquals("old-secret",prefs.getString("code",""));
 }
 @Test public void failedEncryptionPreservesPlaintextForRetry()throws Exception{
  Context context=RuntimeEnvironment.getApplication();SharedPreferences prefs=context.getSharedPreferences("failed-migration",0);
  prefs.edit().clear().putString("code","legacy-secret").putString("tree","content://tree").commit();
  LanPairs.Codec broken=new LanPairs.Codec(){public byte[] encrypt(byte[] b)throws Exception{throw new java.io.IOException();}public byte[] decrypt(byte[] b){return b;}};
  try{new LanPairs(prefs,broken).list();fail();}catch(org.json.JSONException expected){}
  assertEquals("legacy-secret",prefs.getString("code",""));assertFalse(prefs.contains("folderPairsEncrypted"));
 }
}
