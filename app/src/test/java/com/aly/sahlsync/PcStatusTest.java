package com.aly.sahlsync;

import static org.junit.Assert.*;

import org.json.JSONObject;
import org.junit.Test;

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner.class)
@org.robolectric.annotation.Config(sdk = 34)
public final class PcStatusTest {
 @Test public void parsesValidPcStatusPayload() throws Exception {
  String raw = "{"
   + "\"schema_version\":1,"
   + "\"pc_name\":\"STUDIO-PC\","
   + "\"app_version\":\"2.0.0\","
   + "\"updated_at\":\"2026-05-01T12:00:00Z\","
   + "\"disk_free_gb\":54.6,"
   + "\"overall_state\":\"syncing\","
   + "\"paused\":false,"
   + "\"profiles\":[{"
   + "\"id\":\"p1\",\"name\":\"Work Docs\",\"stage\":\"SEEDING\",\"mode\":\"two_way\","
   + "\"status\":\"syncing\",\"percent\":68.4,\"uploaded_gb\":6.84,\"total_gb\":10.0,"
   + "\"files_done\":120,\"files_total\":200,\"speed_text\":\"13.6 MiB/s\",\"eta_text\":\"4m10s\","
   + "\"batch_num\":2,\"current_action\":\"Seeding batch #2\",\"last_error\":\"\",\"online_only_dehydrate\":true"
   + "}]"
   + "}";
  PcStatus status = PcStatus.parse(raw);
  assertEquals(1, status.schemaVersion);
  assertEquals("STUDIO-PC", status.pcName);
  assertEquals("2.0.0", status.appVersion);
  assertEquals(54.6, status.diskFreeGb, 0.01);
  assertEquals("syncing", status.overallState);
  assertFalse(status.paused);
  assertEquals(68, status.overallPercent());
  assertEquals(1, status.profiles.size());
  PcStatus.ProfileStatus p = status.profiles.get(0);
  assertEquals("Work Docs", p.name);
  assertEquals("two_way", p.mode);
  assertTrue(p.onlineOnlyDehydrate);
  assertEquals("13.6 MiB/s", p.speedText);
  assertEquals(120, p.filesDone);
  assertEquals(200, p.filesTotal);
 }

 @Test public void computesUpdatedAgeMinutes() throws Exception {
  PcStatus s = PcStatus.parse("{\"updated_at\":\"2026-05-01T12:00:00Z\",\"profiles\":[]}");
  long fiveMinLater = java.time.Instant.parse("2026-05-01T12:05:00Z").toEpochMilli();
  assertEquals(5L, s.updatedAgeMinutes(fiveMinLater));
 }

 @Test public void buildsValidRemoteCommands() throws Exception {
  JSONObject sync = new JSONObject(PcStatus.buildCommandJson("sync_now", "2026-05-01T12:10:00Z"));
  assertEquals("sync_now", sync.getString("command"));
  assertEquals("2026-05-01T12:10:00Z", sync.getString("issued_at"));
  assertEquals("android", sync.getString("source"));

  JSONObject pause = new JSONObject(PcStatus.buildCommandJson("PAUSE", "2026-05-01T12:11:00Z"));
  assertEquals("pause", pause.getString("command"));
 }

 @Test(expected = IllegalArgumentException.class)
 public void rejectsInvalidRemoteCommand() throws Exception {
  PcStatus.buildCommandJson("wipe_pc", "2026-05-01T12:10:00Z");
 }
}
