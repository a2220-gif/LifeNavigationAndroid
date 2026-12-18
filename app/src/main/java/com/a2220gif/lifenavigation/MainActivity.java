
package com.a2220gif.lifenavigation;
import android.app.Activity;
import android.graphics.BitmapFactory;
import android.graphics.Bitmap;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.face.Face;
import com.google.mlkit.vision.face.FaceDetection;
import com.google.mlkit.vision.face.FaceDetector;
import com.google.mlkit.vision.face.FaceDetectorOptions;
import com.google.mlkit.vision.pose.Pose;
import com.google.mlkit.vision.pose.PoseDetection;
import com.google.mlkit.vision.pose.PoseDetector;
import com.google.mlkit.vision.pose.defaults.PoseDetectorOptions;
import com.google.mlkit.vision.pose.PoseLandmark;
import com.google.android.gms.tasks.Tasks;
import java.util.concurrent.TimeUnit;
import android.webkit.JavascriptInterface;
import android.util.Base64;
import java.io.OutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileInputStream;
import java.security.MessageDigest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import android.os.Bundle;
import android.content.Intent;
import android.net.Uri;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

public class MainActivity extends Activity {
 private WebView webView;
 private android.webkit.ValueCallback<Uri[]> fileChooserCallback;
 private byte[] pendingDownloadBytes;
 private String pendingDownloadName,pendingDownloadMime;
 private final ExecutorService backgroundExecutor=Executors.newFixedThreadPool(4);
 private synchronized void backgroundLog(String stage,String detail){
  try{File dir=backgroundCacheDir();if(!dir.exists())dir.mkdirs();File log=new File(dir,"background-crawl.log");
   if(log.exists()&&log.length()>2*1024*1024){File old=new File(dir,"background-crawl.previous.log");if(old.exists())old.delete();log.renameTo(old);}
   String line=System.currentTimeMillis()+" ["+stage+"] "+String.valueOf(detail).replace("\n"," ")+"\n";
   try(FileOutputStream out=new FileOutputStream(log,true)){out.write(line.getBytes("UTF-8"));}
  }catch(Exception ignored){}
 }
 private File backgroundCacheDir(){
  File base=getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES);
  if(base==null)base=getFilesDir();
  return new File(base,"图片缓存");
 }
 private void saveRejectedRecognitionImage(byte[] data,String ext)throws Exception{
  File dir=new File(backgroundCacheDir(),"未通过识别");
  if(!dir.exists()&&!dir.mkdirs())return;
  byte[] digest=MessageDigest.getInstance("SHA-256").digest(data);
  StringBuilder hash=new StringBuilder();
  for(byte b:digest)hash.append(String.format("%02x",b));
  File out=new File(dir,hash.toString()+ext);
  if(!out.exists())try(FileOutputStream stream=new FileOutputStream(out)){stream.write(data);}
 }


 // 本地人物形体识别：使用 ML Kit Pose Detection 检测人体姿态关键点，不要求识别到脸。
 // 至少需要若干可信身体关键点，并出现肩/髋/膝/踝等躯干或肢体点；模型在本机运行，不上传图片。
 private boolean hasPersonBody(byte[] data){
  Bitmap bitmap=null;PoseDetector detector=null;
  try{
   BitmapFactory.Options opts=new BitmapFactory.Options();opts.inJustDecodeBounds=true;
   BitmapFactory.decodeByteArray(data,0,data.length,opts);
   if(opts.outWidth<1||opts.outHeight<1)return false;
   int sample=1;while(Math.max(opts.outWidth/sample,opts.outHeight/sample)>1280)sample*=2;
   opts.inJustDecodeBounds=false;opts.inSampleSize=sample;opts.inPreferredConfig=Bitmap.Config.ARGB_8888;
   bitmap=BitmapFactory.decodeByteArray(data,0,data.length,opts);if(bitmap==null)return false;
   PoseDetectorOptions options=new PoseDetectorOptions.Builder()
    .setDetectorMode(PoseDetectorOptions.SINGLE_IMAGE_MODE).build();
   detector=PoseDetection.getClient(options);
   Pose pose=Tasks.await(detector.process(InputImage.fromBitmap(bitmap,0)),15,TimeUnit.SECONDS);
   if(pose!=null){
    int confident=0;boolean torsoOrLimb=false;
    for(PoseLandmark point:pose.getAllPoseLandmarks()){
     if(point.getInFrameLikelihood()<0.35f)continue;
     confident++;
     int type=point.getLandmarkType();
     if(type==PoseLandmark.LEFT_SHOULDER||type==PoseLandmark.RIGHT_SHOULDER||
        type==PoseLandmark.LEFT_HIP||type==PoseLandmark.RIGHT_HIP||
        type==PoseLandmark.LEFT_KNEE||type==PoseLandmark.RIGHT_KNEE||
        type==PoseLandmark.LEFT_ANKLE||type==PoseLandmark.RIGHT_ANKLE||
        type==PoseLandmark.LEFT_ELBOW||type==PoseLandmark.RIGHT_ELBOW)torsoOrLimb=true;
    }
    if(confident>=5&&torsoOrLimb)return true;
   }
  }catch(Exception e){backgroundLog("pose-detection-error",e.toString());}finally{if(detector!=null)detector.close();if(bitmap!=null)bitmap.recycle();}
  return false;
 }

 // 本地 AI 人脸识别：保留原有人脸检测能力，与人体形体识别并行使用。
 private boolean hasPersonFace(byte[] data){
  Bitmap bitmap=null;FaceDetector detector=null;
  try{
   BitmapFactory.Options opts=new BitmapFactory.Options();opts.inJustDecodeBounds=true;
   BitmapFactory.decodeByteArray(data,0,data.length,opts);
   if(opts.outWidth<1||opts.outHeight<1)return false;
   int sample=1;while(Math.max(opts.outWidth/sample,opts.outHeight/sample)>1280)sample*=2;
   opts.inJustDecodeBounds=false;opts.inSampleSize=sample;opts.inPreferredConfig=Bitmap.Config.ARGB_8888;
   bitmap=BitmapFactory.decodeByteArray(data,0,data.length,opts);if(bitmap==null)return false;
   FaceDetectorOptions options=new FaceDetectorOptions.Builder()
    .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
    .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_NONE)
    .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_NONE)
    .enableTracking().build();
   detector=FaceDetection.getClient(options);
   java.util.List<Face> faces=Tasks.await(detector.process(InputImage.fromBitmap(bitmap,0)),15,TimeUnit.SECONDS);
   return faces!=null&&!faces.isEmpty();
  }catch(Exception e){backgroundLog("face-detection-error",e.toString());}finally{if(detector!=null)detector.close();if(bitmap!=null)bitmap.recycle();}
  return false;
 }
 private boolean hasPersonFaceOrBody(byte[] data){return hasPersonFace(data)||hasPersonBody(data);}

 private int imageRelevance(String hint,String url){
  String s=(String.valueOf(hint)+" "+String.valueOf(url)).toLowerCase();
  int score=0;
  for(String k:new String[]{"asian","korean","japanese","chinese","taiwan","gravure","cosplay","coser","model","portrait","写真","写真集","人像","模特","写真图","gallery","photo","photobook","cover","主图","sexy","glamour","lingerie","swimsuit","bikini","underwear","erotic","nude","uncensored"})if(s.contains(k))score+=5;
  for(String k:new String[]{"hero","featured","main-image","mainvisual","primary-image","gallery-item","photo-item","portrait","large"})if(s.contains(k))score+=8;
  for(String k:new String[]{"thumbnail","thumb","small","mini","preview","avatar","profile-icon"})if(s.contains(k))score-=12;
  for(String k:new String[]{"avatar","logo","icon","sprite","emoji","badge","button","qrcode","favicon","placeholder","loading","tracking","pixel","banner","ad-"})if(s.contains(k))score-=30;
  return score;
 }
 private JSONArray extractImages(String html,String pageUrl){
  java.util.Map<String,Integer> ranked=new java.util.HashMap<>();
  Pattern attr=Pattern.compile("([\\w:-]+)\\s*=\\s*(?:\\\"([^\\\"]*)\\\"|'([^']*)'|([^\\s>]+))");
  Pattern tags=Pattern.compile("<(?:img|source|meta|link)\\b[^>]*>",Pattern.CASE_INSENSITIVE);
  Matcher tag=tags.matcher(html);
  while(tag.find()&&ranked.size()<600){
   String raw=tag.group();java.util.Map<String,String> a=new java.util.HashMap<>();Matcher m=attr.matcher(raw);
   while(m.find()){String v=m.group(2)!=null?m.group(2):(m.group(3)!=null?m.group(3):m.group(4));a.put(m.group(1).toLowerCase(),v);}
   String meta=(a.getOrDefault("property","")+" "+a.getOrDefault("name","")+" "+a.getOrDefault("rel","")).toLowerCase();
   String lower=raw.toLowerCase();boolean imageTag=lower.startsWith("<img")||lower.startsWith("<source");
   if(!(imageTag||meta.contains("image")||meta.contains("thumbnail")||meta.contains("poster")))continue;
   ArrayList<String> values=new ArrayList<>();
   for(String k:new String[]{"data-src","data-original","data-original-src","data-lazy-src","data-lazy","data-url","data-image","data-img","data-echo","data-cfsrc","data-ks-lazyload","data-actualsrc","data-zoom-image","data-flickity-lazyload","data-background","data-bg","data-bg-src","data-large","data-full","data-hi-res-src","src","content","href"})if(a.containsKey(k))values.add(a.get(k));
   for(String key:new String[]{"srcset","data-srcset"})if(a.containsKey(key))for(String part:a.get(key).split(",")){String[] bits=part.trim().split("\\s+");if(bits.length>0)values.add(bits[0]);}
   String hint=raw+" "+a.getOrDefault("alt","")+" "+a.getOrDefault("title","")+" "+a.getOrDefault("class","")+" "+a.getOrDefault("id","");
   for(String v:values){Set<String> one=new LinkedHashSet<>();addImageCandidate(one,pageUrl,v);for(String url:one)ranked.merge(url,imageRelevance(hint,url),Math::max);}
  }
  Matcher css=Pattern.compile("background(?:-image)?\\s*:[^;{}]{0,240}?url\\(\\s*(['\\\"]?)(.*?)\\1\\s*\\)",Pattern.CASE_INSENSITIVE).matcher(html);
  while(css.find()&&ranked.size()<600){Set<String> one=new LinkedHashSet<>();addImageCandidate(one,pageUrl,css.group(2));for(String url:one)ranked.merge(url,imageRelevance(css.group(),url),Math::max);}
  String scripts=html.replace("\\/","/");
  Matcher jsonImages=Pattern.compile("(?i)[\\\"']([^\\\"'\\s<>]{8,500}\\.(?:jpe?g|png|webp|gif|avif)(?:\\?[^\\\"'\\s<>]*)?)[\\\"']").matcher(scripts);
  while(jsonImages.find()&&ranked.size()<600){Set<String> one=new LinkedHashSet<>();addImageCandidate(one,pageUrl,jsonImages.group(1));for(String url:one)ranked.merge(url,imageRelevance(jsonImages.group(),url),Math::max);}
  ArrayList<java.util.Map.Entry<String,Integer>> sorted=new ArrayList<>(ranked.entrySet());
  sorted.sort((a,b)->Integer.compare(b.getValue(),a.getValue()));
  JSONArray out=new JSONArray();for(java.util.Map.Entry<String,Integer> item:sorted){out.put(item.getKey());if(out.length()>=120)break;}return out;
 }
 private void addImageCandidate(Set<String> found,String pageUrl,String value){
  if(value==null)return;String v=value.trim().replace("&amp;","&");
  if(v.isEmpty()||v.startsWith("data:")||v.startsWith("blob:")||v.startsWith("javascript:"))return;
  try{URL u=new URL(new URL(pageUrl),v);String protocol=u.getProtocol();if("https".equalsIgnoreCase(protocol)||"http".equalsIgnoreCase(protocol))found.add(u.toString());}catch(Exception ignored){}
 }
 private void fetchImages(String pageUrl,String requestId){
  backgroundExecutor.execute(()->{
   JSONArray images=new JSONArray();HttpURLConnection c=null;
   try{
    URL u=new URL(pageUrl);if(!"https".equalsIgnoreCase(u.getProtocol())&&!"http".equalsIgnoreCase(u.getProtocol()))throw new Exception("Unsupported");
    c=(HttpURLConnection)u.openConnection();c.setConnectTimeout(12000);c.setReadTimeout(20000);c.setInstanceFollowRedirects(true);
    c.setRequestProperty("User-Agent","Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36");c.setRequestProperty("Accept","text/html,application/xhtml+xml");
    int status=c.getResponseCode();String type=c.getContentType();backgroundLog("page-response","url="+pageUrl+" status="+status+" contentType="+type);
    if(status>=200&&status<300&&type!=null&&type.toLowerCase().contains("html")){
     InputStream in=c.getInputStream();BufferedReader reader=new BufferedReader(new InputStreamReader(in,"UTF-8"));StringBuilder html=new StringBuilder();String line;
     while((line=reader.readLine())!=null&&html.length()<3000000)html.append(line).append('\n');reader.close();images=extractImages(html.toString(),c.getURL().toString());backgroundLog("html-extract","url="+pageUrl+" htmlChars="+html.length()+" candidates="+images.length());
    }else{backgroundLog("page-content-reject","url="+pageUrl+" status="+status+" contentType="+type);}
   }catch(Exception e){backgroundLog("page-fetch-error","url="+pageUrl+" error="+e);}finally{if(c!=null)c.disconnect();}
   final String json=images.toString();backgroundLog("candidate-result","url="+pageUrl+" candidates="+images.length());
   runOnUiThread(()->{if(webView!=null){String id=requestId.replaceAll("[^a-zA-Z0-9_-]","");webView.evaluateJavascript("window.__bgCandidates&&window.__bgCandidates('"+id+"',"+JSONObject.quote(json)+");",null);}});
  });
 }
 @Override protected void onCreate(Bundle state){
  super.onCreate(state);backgroundCacheDir().mkdirs();new File(backgroundCacheDir(),"未通过识别").mkdirs();webView=new WebView(this);setContentView(webView);WebSettings s=webView.getSettings();
  s.setJavaScriptEnabled(true);s.setDomStorageEnabled(true);s.setDatabaseEnabled(true);s.setSupportMultipleWindows(true);s.setJavaScriptCanOpenWindowsAutomatically(true);s.setLoadsImagesAutomatically(true);s.setLoadWithOverviewMode(true);s.setUseWideViewPort(true);
  webView.setWebViewClient(new WebViewClient(){@Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest r){Uri u=r.getUrl();String scheme=u.getScheme();if("http".equals(scheme)||"https".equals(scheme)){v.loadUrl(u.toString());return true;}return false;}});
  webView.addJavascriptInterface(new Object(){
   @JavascriptInterface public void saveFile(String name,String mime,String base64){try{pendingDownloadName=name;pendingDownloadMime=mime;pendingDownloadBytes=Base64.decode(base64,Base64.DEFAULT);runOnUiThread(()->{Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT);i.addCategory(Intent.CATEGORY_OPENABLE);i.setType(pendingDownloadMime==null||pendingDownloadMime.isEmpty()?"application/octet-stream":pendingDownloadMime);i.putExtra(Intent.EXTRA_TITLE,pendingDownloadName);startActivityForResult(i,2026);});}catch(Exception e){runOnUiThread(()->android.widget.Toast.makeText(MainActivity.this,"准备下载失败",android.widget.Toast.LENGTH_SHORT).show());}}
   @JavascriptInterface public void cacheBackgroundImage(String imageUrl,String pageUrl){
    backgroundExecutor.execute(()->{HttpURLConnection c=null;boolean cachedOk=false;try{
     URL u=new URL(imageUrl);if(!"https".equalsIgnoreCase(u.getProtocol())&&!"http".equalsIgnoreCase(u.getProtocol()))return;
     c=(HttpURLConnection)u.openConnection();c.setConnectTimeout(12000);c.setReadTimeout(20000);c.setInstanceFollowRedirects(true);
     c.setRequestProperty("User-Agent","Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36");c.setRequestProperty("Accept","image/*");if(pageUrl!=null&&pageUrl.startsWith("http"))c.setRequestProperty("Referer",pageUrl);
     int status=c.getResponseCode();String type=(c.getContentType()==null?"":c.getContentType().split(";")[0]).toLowerCase();
     if(status<200||status>=300){backgroundLog("image-http-error","url="+imageUrl+" status="+status+" type="+type);return;}
     if(!type.startsWith("image/")){backgroundLog("image-mime-reject","url="+imageUrl+" status="+status+" type="+type);return;}
     InputStream in=c.getInputStream();java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();byte[] buf=new byte[8192];int n;
     while((n=in.read(buf))!=-1){if(bytes.size()+n>20*1024*1024){in.close();backgroundLog("download-reject","over-20MB url="+imageUrl);return;}bytes.write(buf,0,n);}in.close();byte[] data=bytes.toByteArray();if(data.length==0)return;
     String ext=type.contains("png")?".png":type.contains("webp")?".webp":type.contains("gif")?".gif":type.contains("avif")?".avif":".jpg";
     if(data.length<16){backgroundLog("image-invalid","url="+imageUrl+" bytes="+data.length);saveRejectedRecognitionImage(data,ext);return;}
     BitmapFactory.Options bounds=new BitmapFactory.Options();bounds.inJustDecodeBounds=true;BitmapFactory.decodeByteArray(data,0,data.length,bounds);
     backgroundLog("image-downloaded","url="+imageUrl+" bytes="+data.length+" mime="+type+" width="+bounds.outWidth+" height="+bounds.outHeight);
     if(bounds.outWidth<1||bounds.outHeight<1){backgroundLog("image-decode-failed","url="+imageUrl);saveRejectedRecognitionImage(data,ext);return;}
     if(bounds.outHeight<=bounds.outWidth){backgroundLog("image-orientation-reject","url="+imageUrl+" width="+bounds.outWidth+" height="+bounds.outHeight);saveRejectedRecognitionImage(data,ext);return;}
     boolean face=hasPersonFace(data);boolean body=hasPersonBody(data);backgroundLog("ai-result","url="+imageUrl+" face="+face+" body="+body);
     if(!face&&!body){backgroundLog("ai-reject","url="+imageUrl);saveRejectedRecognitionImage(data,ext);return;}
     byte[] digest=MessageDigest.getInstance("SHA-256").digest(data);StringBuilder hash=new StringBuilder();for(byte b:digest)hash.append(String.format("%02x",b));
     File dir=backgroundCacheDir();if(!dir.exists()&&!dir.mkdirs())return;
     String key=hash.toString();File[] existing=dir.listFiles();String cachedName=key+ext;
     if(existing!=null)for(File f:existing)if(f.getName().startsWith(key+".")){cachedName=f.getName();break;}
     File out=new File(dir,cachedName);if(!out.exists())try(FileOutputStream stream=new FileOutputStream(out)){stream.write(data);}
     cachedOk=true;getSharedPreferences("image_cache_index",MODE_PRIVATE).edit().putString(pageUrl,cachedName).apply();backgroundLog("image-cache-success","page="+pageUrl+" file="+cachedName+" bytes="+data.length);runOnUiThread(()->{if(webView!=null){String cached=getCachedSiteThumbnail(pageUrl);webView.evaluateJavascript("window.__siteThumbCached("+JSONObject.quote(pageUrl)+","+JSONObject.quote(cached)+");window.__bgImageCached&&window.__bgImageCached("+JSONObject.quote(imageUrl)+","+JSONObject.quote(pageUrl)+",true);",null);}});
    }catch(Exception e){backgroundLog("image-download-error","url="+imageUrl+" error="+e);}finally{if(c!=null)c.disconnect();if(!cachedOk)runOnUiThread(()->{if(webView!=null)webView.evaluateJavascript("window.__bgImageCached&&window.__bgImageCached("+JSONObject.quote(imageUrl)+","+JSONObject.quote(pageUrl)+",false);",null);});}});
   }
   @JavascriptInterface public String getCachedBackgroundImages(){
    try{
     File base=getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES);if(base==null)base=getFilesDir();File dir=new File(base,"图片缓存");
     File[] files=dir.listFiles();if(files==null)return "[]";
     java.util.Arrays.sort(files,(x,y)->Long.compare(y.lastModified(),x.lastModified()));
     android.content.SharedPreferences prefs=getSharedPreferences("image_cache_index",MODE_PRIVATE);
     JSONArray out=new JSONArray();int count=0;
     for(File file:files){if(!file.isFile()||file.length()>20*1024*1024||count>=200||file.getName().endsWith(".log"))continue;
      String name=file.getName().toLowerCase();String mime=name.endsWith(".png")?"image/png":name.endsWith(".webp")?"image/webp":name.endsWith(".gif")?"image/gif":name.endsWith(".avif")?"image/avif":"image/jpeg";
      String siteUrl="asian-photo-cache";for(java.util.Map.Entry<String,?> entry:prefs.getAll().entrySet())if(file.getName().equals(String.valueOf(entry.getValue()))){siteUrl=entry.getKey();break;}
      try(InputStream in=new java.io.FileInputStream(file)){java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();byte[] buf=new byte[8192];int n;while((n=in.read(buf))!=-1){if(bytes.size()+n>20*1024*1024)break;bytes.write(buf,0,n);}byte[] cachedData=bytes.toByteArray();if(cachedData.length==0||!hasPersonFaceOrBody(cachedData))continue;
       JSONObject item=new JSONObject();item.put("source","data:"+mime+";base64,"+Base64.encodeToString(cachedData,Base64.NO_WRAP));item.put("siteUrl",siteUrl);out.put(item);count++;
      }catch(Exception ignored){}
     }
     return out.toString();
    }catch(Exception e){return "[]";}
   }
   @JavascriptInterface public String getCachedSiteThumbnail(String pageUrl){
    try{
     android.content.SharedPreferences prefs=getSharedPreferences("image_cache_index",MODE_PRIVATE);
     String cachedName=prefs.getString(pageUrl,null);if(cachedName==null)return "";
     File base=getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES);if(base==null)base=getFilesDir();File file=new File(new File(base,"图片缓存"),cachedName);
     if(!file.isFile()||file.length()>20*1024*1024)return "";
     String lower=cachedName.toLowerCase();String mime=lower.endsWith(".png")?"image/png":lower.endsWith(".webp")?"image/webp":lower.endsWith(".gif")?"image/gif":lower.endsWith(".avif")?"image/avif":"image/jpeg";
     try(InputStream in=new java.io.FileInputStream(file)){java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();byte[] buf=new byte[8192];int n;while((n=in.read(buf))!=-1){if(bytes.size()+n>20*1024*1024)return "";bytes.write(buf,0,n);}return "data:"+mime+";base64,"+Base64.encodeToString(bytes.toByteArray(),Base64.NO_WRAP);}
    }catch(Exception ignored){return "";}
   }
   @JavascriptInterface public void deleteCachedBackgroundImage(String imageUrl,String pageUrl){
    backgroundExecutor.execute(()->{HttpURLConnection c=null;try{
     File base=getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES);if(base==null)base=getFilesDir();File dir=new File(base,"图片缓存");
     android.content.SharedPreferences prefs=getSharedPreferences("image_cache_index",MODE_PRIVATE);
     String mapped=prefs.getString(imageUrl,null);
     if(mapped!=null){File target=new File(dir,mapped);if(target.isFile())target.delete();prefs.edit().remove(imageUrl).apply();return;}
     if(imageUrl!=null&&imageUrl.startsWith("data:image/")){
      int comma=imageUrl.indexOf(',');if(comma<0)return;byte[] data=Base64.decode(imageUrl.substring(comma+1),Base64.DEFAULT);
      byte[] digest=MessageDigest.getInstance("SHA-256").digest(data);StringBuilder hash=new StringBuilder();for(byte b:digest)hash.append(String.format("%02x",b));
      File[] cached=dir.listFiles();String prefix=hash.toString()+".";if(cached!=null)for(File f:cached)if(f.getName().startsWith(prefix))f.delete();
      android.content.SharedPreferences.Editor editor=prefs.edit();for(java.util.Map.Entry<String,?> entry:prefs.getAll().entrySet())if(String.valueOf(entry.getValue()).startsWith(prefix))editor.remove(entry.getKey());editor.apply();return;
     }
     URL u=new URL(imageUrl);if(!"https".equalsIgnoreCase(u.getProtocol())&&!"http".equalsIgnoreCase(u.getProtocol()))return;
     c=(HttpURLConnection)u.openConnection();c.setConnectTimeout(9000);c.setReadTimeout(12000);c.setInstanceFollowRedirects(true);
     c.setRequestProperty("User-Agent","Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36");c.setRequestProperty("Accept","image/*");if(pageUrl!=null&&pageUrl.startsWith("http"))c.setRequestProperty("Referer",pageUrl);
     int status=c.getResponseCode();String type=(c.getContentType()==null?"":c.getContentType().split(";")[0]).toLowerCase();if(status<200||status>=300||!type.startsWith("image/"))return;
     try(InputStream in=c.getInputStream()){java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();byte[] buf=new byte[8192];int n;while((n=in.read(buf))!=-1){if(bytes.size()+n>5*1024*1024)return;bytes.write(buf,0,n);}byte[] digest=MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray());StringBuilder hash=new StringBuilder();for(byte b:digest)hash.append(String.format("%02x",b));File[] cached=dir.listFiles();if(cached!=null)for(File f:cached)if(f.getName().startsWith(hash.toString()+"."))f.delete();}
    }catch(Exception ignored){}finally{if(c!=null)c.disconnect();}});
   }
   @JavascriptInterface public void exportImageCache(){
    backgroundExecutor.execute(()->{try{
     File dir=new File(getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES),"图片缓存");File[] files=dir.listFiles();
     if(files==null||files.length==0){runOnUiThread(()->android.widget.Toast.makeText(MainActivity.this,"图片缓存为空",android.widget.Toast.LENGTH_SHORT).show());return;}
     java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();
     try(ZipOutputStream zip=new ZipOutputStream(bytes)){for(File file:files){if(!file.isFile())continue;zip.putNextEntry(new ZipEntry(file.getName()));try(InputStream in=new java.io.FileInputStream(file)){byte[] b=new byte[8192];int n;while((n=in.read(b))!=-1)zip.write(b,0,n);}zip.closeEntry();}}
     pendingDownloadName="生活导航-图片缓存.zip";pendingDownloadMime="application/zip";pendingDownloadBytes=bytes.toByteArray();
     runOnUiThread(()->{Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT);i.addCategory(Intent.CATEGORY_OPENABLE);i.setType("application/zip");i.putExtra(Intent.EXTRA_TITLE,pendingDownloadName);startActivityForResult(i,2026);});
    }catch(Exception e){runOnUiThread(()->android.widget.Toast.makeText(MainActivity.this,"导出失败",android.widget.Toast.LENGTH_SHORT).show());}});
   }
   @JavascriptInterface public void requestImageCandidates(String url,String id){backgroundLog("crawl-start","url="+url+" id="+id);fetchImages(url,id);runOnUiThread(()->{if(webView!=null)webView.evaluateJavascript("window.__collectLiveBackgroundImages&&window.__collectLiveBackgroundImages("+JSONObject.quote(url)+","+JSONObject.quote(id)+")",null);});}
   @JavascriptInterface public void submitLiveImageCandidates(String url,String id,String json){backgroundLog("webview-dom","url="+url+" id="+id+" chars="+(json==null?0:json.length()));runOnUiThread(()->{if(webView!=null)webView.evaluateJavascript("window.__bgAppendCandidates&&window.__bgAppendCandidates("+JSONObject.quote(id)+","+JSONObject.quote(json==null?"[]":json)+")",null);});}
   @JavascriptInterface public void exportBackgroundLogs(){runOnUiThread(()->{try{File log=new File(backgroundCacheDir(),"background-crawl.log");byte[] data;if(log.isFile()){try(InputStream in=new FileInputStream(log);java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream()){byte[] buf=new byte[8192];int n;while((n=in.read(buf))!=-1)bytes.write(buf,0,n);data=bytes.toByteArray();}}else data="暂无抓取日志".getBytes("UTF-8");pendingDownloadName="生活导航-背景抓取详细日志.txt";pendingDownloadMime="text/plain";pendingDownloadBytes=data;Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT);i.addCategory(Intent.CATEGORY_OPENABLE);i.setType("text/plain");i.putExtra(Intent.EXTRA_TITLE,pendingDownloadName);startActivityForResult(i,2026);}catch(Exception e){backgroundLog("log-export-error",e.toString());android.widget.Toast.makeText(MainActivity.this,"导出日志失败："+e.getMessage(),android.widget.Toast.LENGTH_LONG).show();}});}
  },"AndroidBridge");
  webView.setWebChromeClient(new WebChromeClient(){
   @Override public boolean onShowFileChooser(WebView v,android.webkit.ValueCallback<Uri[]> cb,FileChooserParams p){if(fileChooserCallback!=null)fileChooserCallback.onReceiveValue(null);fileChooserCallback=cb;Intent i=new Intent(Intent.ACTION_GET_CONTENT);i.addCategory(Intent.CATEGORY_OPENABLE);i.setType("*/*");i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);startActivityForResult(Intent.createChooser(i,"选择要保存的文件"),2025);return true;}
   @Override public boolean onCreateWindow(WebView v,boolean dialog,boolean gesture,android.os.Message msg){WebView popup=new WebView(MainActivity.this);popup.setWebViewClient(new WebViewClient(){@Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest r){openExternal(r.getUrl());return true;}@Override public void onPageStarted(WebView v,String url,android.graphics.Bitmap icon){if(url!=null&&(url.startsWith("http://")||url.startsWith("https://")))openExternal(Uri.parse(url));}});WebView.WebViewTransport t=(WebView.WebViewTransport)msg.obj;t.setWebView(popup);msg.sendToTarget();return true;}
  });
  if(state==null)webView.loadUrl("file:///android_asset/page.html");else webView.restoreState(state);
 }
 @Override protected void onActivityResult(int requestCode,int resultCode,Intent data){
  super.onActivityResult(requestCode,resultCode,data);
  if(requestCode==2025&&fileChooserCallback!=null){Uri[] results=null;if(resultCode==RESULT_OK&&data!=null){if(data.getClipData()!=null){int n=data.getClipData().getItemCount();results=new Uri[n];for(int i=0;i<n;i++)results[i]=data.getClipData().getItemAt(i).getUri();}else if(data.getData()!=null)results=new Uri[]{data.getData()};}fileChooserCallback.onReceiveValue(results);fileChooserCallback=null;}
  else if(requestCode==2026){if(resultCode==RESULT_OK&&data!=null&&data.getData()!=null&&pendingDownloadBytes!=null){try(OutputStream out=getContentResolver().openOutputStream(data.getData())){if(out!=null)out.write(pendingDownloadBytes);android.widget.Toast.makeText(this,"文件已保存",android.widget.Toast.LENGTH_SHORT).show();}catch(Exception e){android.widget.Toast.makeText(this,"保存失败",android.widget.Toast.LENGTH_SHORT).show();}}pendingDownloadBytes=null;}
 }
 private void openExternal(Uri uri){try{startActivity(new Intent(Intent.ACTION_VIEW,uri));}catch(Exception ignored){}}
 @Override public void onBackPressed(){if(webView!=null&&webView.canGoBack())webView.goBack();else super.onBackPressed();}
 @Override protected void onSaveInstanceState(Bundle out){if(webView!=null)webView.saveState(out);super.onSaveInstanceState(out);}
 @Override protected void onDestroy(){backgroundExecutor.shutdownNow();super.onDestroy();}
}
