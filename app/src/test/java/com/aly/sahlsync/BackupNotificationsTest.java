package com.aly.sahlsync;

import static org.junit.Assert.*;

import android.app.Notification;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.widget.RemoteViews;
import android.widget.TextView;
import androidx.work.ForegroundInfo;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public final class BackupNotificationsTest {
 private Context context;

 @Before public void setUp(){
  context=RuntimeEnvironment.getApplication();
  Tr.setLanguage(context,"en");
 }

 @SuppressWarnings("deprecation")
 private View inflateCollapsed(Notification notification){
  RemoteViews rv=notification.contentView;
  assertNotNull("Collapsed RemoteViews must be set",rv);
  return rv.apply(context,new FrameLayout(context));
 }

 @SuppressWarnings("deprecation")
 private View inflateExpanded(Notification notification){
  RemoteViews rv=notification.bigContentView;
  assertNotNull("Expanded RemoteViews must be set",rv);
  return rv.apply(context,new FrameLayout(context));
 }

 @Test public void statusNotificationUsesDecoratedStyleMintPillAndInsetPanel(){
  Notification n=BackupNotifications.buildStatusNotification(context);
  assertEquals(BackupNotifications.STATUS,n.getChannelId());
  assertEquals(Notification.DecoratedCustomViewStyle.class.getName(),n.extras.getString(Notification.EXTRA_TEMPLATE));
  assertEquals("Sahl Sync",n.extras.getCharSequence(Notification.EXTRA_TITLE));
  assertEquals("Tap to check your backups",n.extras.getCharSequence(Notification.EXTRA_TEXT));
  assertNotNull(n.contentIntent);
  assertTrue((n.flags&Notification.FLAG_ONGOING_EVENT)!=0);
  assertTrue((n.flags&Notification.FLAG_ONLY_ALERT_ONCE)!=0);

  View collapsed=inflateCollapsed(n);
  TextView collapsedPill=collapsed.findViewById(R.id.sahl_notif_pill);
  assertEquals("Ready",collapsedPill.getText().toString());
  assertEquals(BackupNotifications.PILL_TEXT_MINT,collapsedPill.getCurrentTextColor());
  assertEquals(View.GONE,collapsed.findViewById(R.id.sahl_notif_progress).getVisibility());

  View expanded=inflateExpanded(n);
  TextView expandedPill=expanded.findViewById(R.id.sahl_notif_pill);
  assertEquals("Ready",expandedPill.getText().toString());
  assertEquals(BackupNotifications.PILL_TEXT_MINT,expandedPill.getCurrentTextColor());
  assertEquals(View.GONE,expanded.findViewById(R.id.sahl_notif_progress_section).getVisibility());
  assertEquals("Tap to check your backups",((TextView)expanded.findViewById(R.id.sahl_notif_detail)).getText().toString());
 }

 @Test public void runningNotificationUsesGoldPillAndIndeterminateProgress(){
  ForegroundInfo info=BackupNotifications.running(context,42,"Photos");
  assertEquals(42,info.getNotificationId());
  Notification n=info.getNotification();
  assertEquals(BackupNotifications.RUNNING,n.getChannelId());
  assertEquals(Notification.DecoratedCustomViewStyle.class.getName(),n.extras.getString(Notification.EXTRA_TEMPLATE));
  assertEquals("Backing up: Photos",n.extras.getCharSequence(Notification.EXTRA_TITLE));
  assertEquals("You can leave Sahl Sync while this backup runs.",n.extras.getCharSequence(Notification.EXTRA_TEXT));
  assertNotNull(n.contentIntent);

  View collapsed=inflateCollapsed(n);
  TextView pill=collapsed.findViewById(R.id.sahl_notif_pill);
  assertEquals("Syncing",pill.getText().toString());
  assertEquals(BackupNotifications.PILL_TEXT_GOLD,pill.getCurrentTextColor());
  ProgressBar collapsedBar=collapsed.findViewById(R.id.sahl_notif_progress);
  assertEquals(View.VISIBLE,collapsedBar.getVisibility());
  assertTrue(collapsedBar.isIndeterminate());

  View expanded=inflateExpanded(n);
  assertEquals(View.VISIBLE,expanded.findViewById(R.id.sahl_notif_progress_section).getVisibility());
  assertEquals(View.GONE,expanded.findViewById(R.id.sahl_notif_progress_percent).getVisibility());
  assertEquals("Photos",((TextView)expanded.findViewById(R.id.sahl_notif_panel_label)).getText().toString());
  assertEquals("You can leave Sahl Sync while this backup runs.",((TextView)expanded.findViewById(R.id.sahl_notif_detail)).getText().toString());
 }

 @Test public void lanRunningNotificationShowsDeterminateProgressAndStopAction(){
  PendingIntent stop=PendingIntent.getBroadcast(context,99,new Intent("stop"),PendingIntent.FLAG_IMMUTABLE);
  ForegroundInfo info=BackupNotifications.lanRunning(context,77,"Syncing with PC: Docs","Uploading report.pdf",3,4,stop);
  assertEquals(77,info.getNotificationId());
  Notification n=info.getNotification();
  assertEquals(BackupNotifications.RUNNING,n.getChannelId());
  assertEquals(Notification.DecoratedCustomViewStyle.class.getName(),n.extras.getString(Notification.EXTRA_TEMPLATE));
  assertEquals("Syncing with PC: Docs",n.extras.getCharSequence(Notification.EXTRA_TITLE));
  assertEquals("Uploading report.pdf",n.extras.getCharSequence(Notification.EXTRA_TEXT));
  assertNotNull(n.actions);
  assertEquals(1,n.actions.length);
  assertEquals("Stop",n.actions[0].title.toString());
  assertSame(stop,n.actions[0].actionIntent);

  View expanded=inflateExpanded(n);
  TextView pill=expanded.findViewById(R.id.sahl_notif_pill);
  assertEquals("Syncing",pill.getText().toString());
  assertEquals(BackupNotifications.PILL_TEXT_GOLD,pill.getCurrentTextColor());
  assertEquals("3 / 4",((TextView)expanded.findViewById(R.id.sahl_notif_progress_label)).getText().toString());
  assertEquals("75%",((TextView)expanded.findViewById(R.id.sahl_notif_progress_percent)).getText().toString());
  assertEquals(View.VISIBLE,expanded.findViewById(R.id.sahl_notif_progress_percent).getVisibility());
  ProgressBar bar=expanded.findViewById(R.id.sahl_notif_progress);
  assertFalse(bar.isIndeterminate());
  assertEquals(75,bar.getProgress());
  assertEquals("Uploading report.pdf",((TextView)expanded.findViewById(R.id.sahl_notif_detail)).getText().toString());
 }

 @Test public void finishedNotificationSwitchesBetweenMintSuccessAndCoralWarning(){
  String okSummary="12 files checked, 3 synced (2 uploaded, 1 downloaded), 9 unchanged, 0 conflicts.";
  Notification ok=BackupNotifications.buildFinishedNotification(context,"Camera",false,okSummary);
  assertEquals(BackupNotifications.RESULTS,ok.getChannelId());
  assertEquals(Notification.DecoratedCustomViewStyle.class.getName(),ok.extras.getString(Notification.EXTRA_TEMPLATE));
  assertEquals("Backup: Camera",ok.extras.getCharSequence(Notification.EXTRA_TITLE));
  assertEquals(okSummary,ok.extras.getCharSequence(Notification.EXTRA_TEXT));
  assertTrue((ok.flags&Notification.FLAG_AUTO_CANCEL)!=0);
  View okExpanded=inflateExpanded(ok);
  TextView okPill=okExpanded.findViewById(R.id.sahl_notif_pill);
  assertEquals("Complete",okPill.getText().toString());
  assertEquals(BackupNotifications.PILL_TEXT_MINT,okPill.getCurrentTextColor());
  assertEquals(okSummary,((TextView)okExpanded.findViewById(R.id.sahl_notif_detail)).getText().toString());

  String errSummary="Could not finish. Open Backup activity to see details.";
  Notification err=BackupNotifications.buildFinishedNotification(context,"Camera",true,errSummary);
  assertEquals("Scheduled backup: Camera",err.extras.getCharSequence(Notification.EXTRA_TITLE));
  View errExpanded=inflateExpanded(err);
  TextView errPill=errExpanded.findViewById(R.id.sahl_notif_pill);
  assertEquals("Attention",errPill.getText().toString());
  assertEquals(BackupNotifications.PILL_TEXT_CORAL,errPill.getCurrentTextColor());
 }

 @Test public void resultClassificationAndProgressMathHandleEdgeCases(){
  assertFalse(BackupNotifications.isFailureResult("10 files checked, 2 synced, 8 unchanged, 0 conflicts."));
  assertTrue(BackupNotifications.isFailureResult("10 files checked, 2 synced, 7 unchanged, 1 conflicts."));
  assertTrue(BackupNotifications.isFailureResult("Upload interrupted. Open Backup activity to retry."));
  assertTrue(BackupNotifications.isFailureResult("Microsoft sign-in required. Open Sahl Sync to check your account."));
  assertTrue(BackupNotifications.isFailureResult("Network unavailable after retries. See Backup activity."));
  assertFalse(BackupNotifications.isFailureResult(null));

  assertEquals(-1,BackupNotifications.progressPercent(0,0));
  assertEquals(0,BackupNotifications.progressPercent(-2,10));
  assertEquals(50,BackupNotifications.progressPercent(1,2));
  assertEquals(100,BackupNotifications.progressPercent(15,10));
 }

 @Test public void runningProgressNotificationSupportsDeterminateAndIndeterminateModes(){
  PendingIntent stop=PendingIntent.getBroadcast(context,101,new Intent("stop-cloud"),PendingIntent.FLAG_IMMUTABLE);
  Notification det=BackupNotifications.buildRunningProgressNotification(context,"Docs","report.pdf",64,stop);
  assertEquals(BackupNotifications.RUNNING,det.getChannelId());
  assertEquals(1,det.actions.length);
  assertEquals("Stop",det.actions[0].title.toString());
  View detExpanded=inflateExpanded(det);
  ProgressBar detBar=detExpanded.findViewById(R.id.sahl_notif_progress);
  assertFalse(detBar.isIndeterminate());
  assertEquals(64,detBar.getProgress());
  assertEquals("64%",((TextView)detExpanded.findViewById(R.id.sahl_notif_progress_percent)).getText().toString());
  assertEquals(BackupNotifications.PILL_TEXT_GOLD,((TextView)detExpanded.findViewById(R.id.sahl_notif_pill)).getCurrentTextColor());

  Notification ind=BackupNotifications.buildRunningProgressNotification(context,"Docs","Scanning",-1,stop);
  View indExpanded=inflateExpanded(ind);
  ProgressBar indBar=indExpanded.findViewById(R.id.sahl_notif_progress);
  assertTrue(indBar.isIndeterminate());
  assertEquals(View.GONE,indExpanded.findViewById(R.id.sahl_notif_progress_percent).getVisibility());
 }
}
