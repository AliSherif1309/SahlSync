package com.aly.sahlsync;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.view.View;
import android.widget.RemoteViews;
import androidx.work.ForegroundInfo;
import java.util.Locale;
import java.util.regex.Pattern;

final class BackupNotifications {
 static final String STATUS="backup-status";
 static final String RESULTS="backup-results";
 static final String RUNNING="backup-running";
 static final int ID_STATUS=1;
 static final int ID_RESULT=2;

 static final int PILL_TEXT_GOLD=0xFFF5C84C;
 static final int PILL_TEXT_MINT=0xFF80E5C8;
 static final int PILL_TEXT_CORAL=0xFFFF9B93;

 private static final Pattern NON_ZERO_CONFLICTS=Pattern.compile("\\b[1-9]\\d*\\s+conflict");

 enum PillTone {
  GOLD(R.drawable.bg_sahl_notif_pill_gold,PILL_TEXT_GOLD),
  MINT(R.drawable.bg_sahl_notif_pill_mint,PILL_TEXT_MINT),
  CORAL(R.drawable.bg_sahl_notif_pill_coral,PILL_TEXT_CORAL);
  final int backgroundRes;
  final int textColor;
  PillTone(int backgroundRes,int textColor){
   this.backgroundRes=backgroundRes;
   this.textColor=textColor;
  }
 }

 static boolean permitted(Context context){
  NotificationManager manager=context.getSystemService(NotificationManager.class);
  return manager.areNotificationsEnabled()&&(Build.VERSION.SDK_INT<33
   ||context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED);
 }

 static void refreshStatus(Context context){
  NotificationManager manager=context.getSystemService(NotificationManager.class);
  if(!permitted(context)||!Store.prefs(context).getBoolean("pinnedStatus",false)){
   manager.cancel(ID_STATUS);
   return;
  }
  manager.createNotificationChannel(new NotificationChannel(STATUS,"Pinned backup status",NotificationManager.IMPORTANCE_LOW));
  post(context,null,ID_STATUS,buildStatusNotification(context));
 }

 static Notification buildStatusNotification(Context context){
  String contentTitle="Sahl Sync";
  String contentText="Tap to check your backups";
  String displayTitle=Tr.t(context,contentTitle);
  String displayText=Tr.t(context,contentText);
  String pillText=Tr.t(context,"Ready");
  RemoteViews collapsed=buildCollapsed(context,displayTitle,displayText,pillText,PillTone.MINT,false,0,true);
  RemoteViews expanded=buildExpanded(context,displayTitle,null,pillText,PillTone.MINT,
   false,null,null,0,true,Tr.t(context,"Backup status"),displayText);
  return builder(context,STATUS)
   .setContentTitle(contentTitle)
   .setContentText(contentText)
   .setStyle(new Notification.DecoratedCustomViewStyle())
   .setCustomContentView(collapsed)
   .setCustomBigContentView(expanded)
   .setOngoing(true)
   .setOnlyAlertOnce(true)
   .build();
 }

 static ForegroundInfo running(Context context,int id,String folderName){
  NotificationManager manager=context.getSystemService(NotificationManager.class);
  manager.createNotificationChannel(new NotificationChannel(RUNNING,"Backup in progress",NotificationManager.IMPORTANCE_LOW));
  Notification notification=buildRunningNotification(context,folderName);
  return Build.VERSION.SDK_INT>=29
   ?new ForegroundInfo(id,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
   :new ForegroundInfo(id,notification);
 }

 static Notification buildRunningNotification(Context context,String folderName){
  String safeFolder=safe(folderName,"Sahl Sync");
  String contentTitle="Backing up: "+safeFolder;
  String contentText="You can leave Sahl Sync while this backup runs.";
  String displayText=Tr.t(context,contentText);
  String pillText=Tr.t(context,"Syncing");
  RemoteViews collapsed=buildCollapsed(context,contentTitle,displayText,pillText,PillTone.GOLD,true,0,true);
  RemoteViews expanded=buildExpanded(context,contentTitle,null,pillText,PillTone.GOLD,
   true,Tr.t(context,"Backup in progress"),null,0,true,safeFolder,displayText);
  return builder(context,RUNNING)
   .setContentTitle(contentTitle)
   .setContentText(contentText)
   .setStyle(new Notification.DecoratedCustomViewStyle())
   .setCustomContentView(collapsed)
   .setCustomBigContentView(expanded)
   .setOngoing(true)
   .setOnlyAlertOnce(true)
   .setShowWhen(false)
   .build();
 }

 static Notification buildRunningProgressNotification(Context context,String folderName,String detail,int percent,PendingIntent stop){
  String safeFolder=safe(folderName,"Sahl Sync");
  String safeDetail=safe(detail,"");
  String contentTitle=Tr.t(context,"Backing up: ")+safeFolder;
  String pillText=Tr.t(context,"Syncing");
  boolean indeterminate=percent<0;
  int clamped=indeterminate?0:Math.max(0,Math.min(100,percent));
  String collapsedSubtitle=indeterminate?safeDetail:(clamped+"% · "+safeDetail);
  String progressLabel=Tr.t(context,"Backup in progress");
  String percentText=indeterminate?null:(clamped+"%");
  RemoteViews collapsed=buildCollapsed(context,contentTitle,collapsedSubtitle,pillText,PillTone.GOLD,
   true,clamped,indeterminate);
  RemoteViews expanded=buildExpanded(context,contentTitle,null,pillText,PillTone.GOLD,
   true,progressLabel,percentText,clamped,indeterminate,safeFolder,safeDetail);
  Notification.Builder b=builder(context,RUNNING)
   .setContentTitle(contentTitle)
   .setContentText(safeDetail)
   .setStyle(new Notification.DecoratedCustomViewStyle())
   .setCustomContentView(collapsed)
   .setCustomBigContentView(expanded)
   .setOngoing(true)
   .setOnlyAlertOnce(true)
   .setShowWhen(false);
  if(stop!=null)b.addAction(new Notification.Action.Builder(null,Tr.t(context,"Stop"),stop).build());
  return b.build();
 }

 static void updateRunningProgress(Context context,int id,String folderName,String detail,int percent,PendingIntent stop){
  if(!permitted(context))return;
  NotificationManager manager=context.getSystemService(NotificationManager.class);
  manager.createNotificationChannel(new NotificationChannel(RUNNING,"Backup in progress",NotificationManager.IMPORTANCE_LOW));
  post(context,null,id,buildRunningProgressNotification(context,folderName,detail,percent,stop));
 }

 /** Wi-Fi sync running in the background: live progress and a Stop button in the notification. */
 static ForegroundInfo lanRunning(Context context,int id,String title,String text,int done,int todo,PendingIntent stop){
  NotificationManager manager=context.getSystemService(NotificationManager.class);
  manager.createNotificationChannel(new NotificationChannel(RUNNING,"Backup in progress",NotificationManager.IMPORTANCE_LOW));
  Notification notification=buildLanRunningNotification(context,title,text,done,todo,stop);
  return Build.VERSION.SDK_INT>=29
   ?new ForegroundInfo(id,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
   :new ForegroundInfo(id,notification);
 }

 static Notification buildLanRunningNotification(Context context,String title,String text,int done,int todo,PendingIntent stop){
  String safeTitle=safe(title,Tr.t(context,"Sahl Sync"));
  String safeText=safe(text,"");
  String pillText=Tr.t(context,"Syncing");
  boolean indeterminate=todo<=0;
  int percent=progressPercent(done,todo);
  String collapsedSubtitle=indeterminate?safeText:(percent+"% · "+safeText);
  String progressLabel=indeterminate?Tr.t(context,"Backup in progress"):(Math.max(0,Math.min(done,todo))+" / "+todo);
  String percentText=indeterminate?null:(percent+"%");
  RemoteViews collapsed=buildCollapsed(context,safeTitle,collapsedSubtitle,pillText,PillTone.GOLD,
   true,indeterminate?0:percent,indeterminate);
  RemoteViews expanded=buildExpanded(context,safeTitle,null,pillText,PillTone.GOLD,
   true,progressLabel,percentText,indeterminate?0:percent,indeterminate,safeTitle,safeText);
  Intent open=new Intent(context,LanActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
  return SahlNotif.apply(context,new Notification.Builder(context,RUNNING))
   .setContentIntent(PendingIntent.getActivity(context,1,open,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT))
   .setContentTitle(title)
   .setContentText(text)
   .setStyle(new Notification.DecoratedCustomViewStyle())
   .setCustomContentView(collapsed)
   .setCustomBigContentView(expanded)
   .setOngoing(true)
   .setOnlyAlertOnce(true)
   .setShowWhen(false)
   .addAction(new Notification.Action.Builder(null,Tr.t(context,"Stop"),stop).build())
   .build();
 }

 static void finished(Context context,String folderId,String folderName,boolean scheduled,String result){
  if(!permitted(context)||!Store.prefs(context).getBoolean("backupResults",true))return;
  NotificationManager manager=context.getSystemService(NotificationManager.class);
  manager.createNotificationChannel(new NotificationChannel(RESULTS,"Backup results",NotificationManager.IMPORTANCE_DEFAULT));
  post(context,folderId,ID_RESULT,buildFinishedNotification(context,folderName,scheduled,result));
 }

 static Notification buildFinishedNotification(Context context,String folderName,boolean scheduled,String result){
  String safeFolder=safe(folderName,"Sahl Sync");
  String safeResult=safe(result,"");
  String contentTitle=(scheduled?"Scheduled backup: ":"Backup: ")+safeFolder;
  boolean failure=isFailureResult(safeResult);
  PillTone tone=failure?PillTone.CORAL:PillTone.MINT;
  String pillText=Tr.t(context,failure?"Attention":"Complete");
  String panelLabel=Tr.t(context,scheduled?"Scheduled backup":"Backup")+" · "+safeFolder;
  RemoteViews collapsed=buildCollapsed(context,contentTitle,safeResult,pillText,tone,false,0,false);
  RemoteViews expanded=buildExpanded(context,contentTitle,null,pillText,tone,
   false,null,null,0,false,panelLabel,safeResult);
  return builder(context,RESULTS)
   .setContentTitle(contentTitle)
   .setContentText(safeResult)
   .setStyle(new Notification.DecoratedCustomViewStyle())
   .setCustomContentView(collapsed)
   .setCustomBigContentView(expanded)
   .setAutoCancel(true)
   .build();
 }

 static int progressPercent(int done,int todo){
  if(todo<=0)return -1;
  int clamped=Math.max(0,Math.min(done,todo));
  return (int)Math.round((clamped*100.0)/todo);
 }

 static boolean isFailureResult(String result){
  if(result==null||result.trim().isEmpty())return false;
  String lower=result.toLowerCase(Locale.ROOT);
  if(lower.contains("could not")||lower.contains("interrupted")||lower.contains("required")
   ||lower.contains("unavailable")||lower.contains("failed")||lower.contains("error")
   ||lower.contains("stopped")||result.contains("تعذّر")||result.contains("فشل")||result.contains("خطأ")){
   return true;
  }
  return NON_ZERO_CONFLICTS.matcher(lower).find();
 }

 private static RemoteViews buildCollapsed(Context context,String title,String subtitle,String pillText,PillTone tone,
   boolean showProgress,int progress,boolean indeterminate){
  RemoteViews rv=new RemoteViews(context.getPackageName(),R.layout.sahl_notif_sync_collapsed);
  rv.setTextViewText(R.id.sahl_notif_title,title);
  rv.setTextViewText(R.id.sahl_notif_subtitle,subtitle);
  applyPill(rv,pillText,tone);
  if(showProgress){
   rv.setViewVisibility(R.id.sahl_notif_progress,View.VISIBLE);
   rv.setProgressBar(R.id.sahl_notif_progress,100,progress,indeterminate);
  }else{
   rv.setViewVisibility(R.id.sahl_notif_progress,View.GONE);
  }
  return rv;
 }

 private static RemoteViews buildExpanded(Context context,String title,String subtitle,String pillText,PillTone tone,
   boolean showProgress,String progressLabel,String percentText,int progress,boolean indeterminate,
   String panelLabel,String detail){
  RemoteViews rv=new RemoteViews(context.getPackageName(),R.layout.sahl_notif_sync_expanded);
  rv.setTextViewText(R.id.sahl_notif_title,title);
  if(subtitle!=null&&!subtitle.isEmpty()){
   rv.setViewVisibility(R.id.sahl_notif_subtitle,View.VISIBLE);
   rv.setTextViewText(R.id.sahl_notif_subtitle,subtitle);
  }else{
   rv.setViewVisibility(R.id.sahl_notif_subtitle,View.GONE);
  }
  applyPill(rv,pillText,tone);
  if(showProgress){
   rv.setViewVisibility(R.id.sahl_notif_progress_section,View.VISIBLE);
   rv.setTextViewText(R.id.sahl_notif_progress_label,safe(progressLabel,""));
   if(percentText!=null&&!percentText.isEmpty()){
    rv.setViewVisibility(R.id.sahl_notif_progress_percent,View.VISIBLE);
    rv.setTextViewText(R.id.sahl_notif_progress_percent,percentText);
   }else{
    rv.setViewVisibility(R.id.sahl_notif_progress_percent,View.GONE);
   }
   rv.setProgressBar(R.id.sahl_notif_progress,100,progress,indeterminate);
  }else{
   rv.setViewVisibility(R.id.sahl_notif_progress_section,View.GONE);
  }
  if(panelLabel!=null&&!panelLabel.isEmpty()){
   rv.setViewVisibility(R.id.sahl_notif_panel_label,View.VISIBLE);
   rv.setTextViewText(R.id.sahl_notif_panel_label,panelLabel);
  }else{
   rv.setViewVisibility(R.id.sahl_notif_panel_label,View.GONE);
  }
  rv.setTextViewText(R.id.sahl_notif_detail,safe(detail,""));
  return rv;
 }

 private static void applyPill(RemoteViews rv,String text,PillTone tone){
  rv.setTextViewText(R.id.sahl_notif_pill,text);
  rv.setInt(R.id.sahl_notif_pill,"setBackgroundResource",tone.backgroundRes);
  rv.setTextColor(R.id.sahl_notif_pill,tone.textColor);
 }

 private static String safe(String value,String fallback){
  return value==null||value.isEmpty()?fallback:value;
 }

 private static Notification.Builder builder(Context context,String channel){
  Intent open=new Intent(context,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
  PendingIntent action=PendingIntent.getActivity(context,0,open,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
  return SahlNotif.apply(context,new Notification.Builder(context,channel)).setContentIntent(action);
 }

 private static void post(Context context,String tag,int id,Notification notification){
  try{context.getSystemService(NotificationManager.class).notify(tag,id,notification);}
  catch(SecurityException ignored){/* Permission may have changed since the check. */}
 }
}
