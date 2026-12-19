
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
import java.security.MessageDigest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import android.os.Bundle;
import android.content.Intent;
import android.net.Uri;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Button;
import android.webkit.CookieManager;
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
 private WebView crawlerWebView;
 private WebView previewWebView;
 private FrameLayout rootLayout,previewContainer;
 private TextView previewTitle;
 private final Handler mainHandler=new Handler(Looper.getMainLooper());
 private final Object crawlerLock=new Object();
 private android.webkit.ValueCallback<Uri[]> fileChooserCallback;
 private byte[] pendingDownloadBytes;
 private String pendingDownloadName,pendingDownloadMime;
 private final ExecutorService backgroundExecutor=Executors.newFixedThreadPool(4);
 private final ExecutorService crawlerExecutor=Executors.newSingleThreadExecutor();
 private final Set<String> activeCrawlerRequests=java.util.concurrent.ConcurrentHashMap.newKeySet();
 private final Set<String> activeImageDownloads=java.util.concurrent.ConcurrentHashMap.newKeySet();
 private final Set<String> screenshotCropHashes=java.util.concurrent.ConcurrentHashMap.newKeySet();
 private final Set<String> crawlerNetworkImages=java.util.concurrent.ConcurrentHashMap.newKeySet();
 private final Set<String> crawlerNetworkApis=java.util.concurrent.ConcurrentHashMap.newKeySet();
 private File backgroundCacheDir(){
  File base=getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES);
  if(base==null)base=getFilesDir();
  return new File(base,"图片缓存");
 }
 // 后台诊断日志：仅保存在应用私有目录，不提供软件内入口、不上传。
 private synchronized void backgroundLog(String event,String detail){
  try{
   File dir=backgroundCacheDir();if(!dir.exists()&&!dir.mkdirs())return;
   File log=new File(dir,"background-crawl.log"),previous=new File(dir,"background-crawl.previous.log");
   if(log.exists()&&log.length()>2*1024*1024){if(previous.exists())previous.delete();log.renameTo(previous);}
   String line=System.currentTimeMillis()+" ["+event+"] "+String.valueOf(detail).replace("\r"," ").replace("\n"," ")+"\n";
   try(FileOutputStream out=new FileOutputStream(log,true)){out.write(line.getBytes("UTF-8"));}
  }catch(Exception ignored){}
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
    if(confident>=3&&torsoOrLimb)return true;
   }
  }catch(Exception ignored){}finally{if(detector!=null)detector.close();if(bitmap!=null)bitmap.recycle();}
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
  }catch(Exception ignored){}finally{if(detector!=null)detector.close();if(bitmap!=null)bitmap.recycle();}
  return false;
 }
 // 三路人物识别融合结果：人脸与人体姿态分别提供证据，人物层负责融合，不把单一模型失败当作否定。
 private static class PersonRecognitionResult {
  final boolean faceDetected,bodyDetected,personDetected;
  final float faceScore,bodyScore,personScore;
  PersonRecognitionResult(boolean face,boolean body){
   faceDetected=face;bodyDetected=body;
   faceScore=face?0.85f:0.0f;bodyScore=body?0.80f:0.0f;
   personDetected=face||body;
   personScore=face&&body?0.98f:(face?faceScore:(body?bodyScore:0.0f));
  }
 }
 // AI人物识别融合层：人脸识别与人体形态/姿态识别独立运行，任一可靠证据即可确认人物。
 // 双路同时命中时提高融合置信度；日志用于分析识别表现和后续规则迭代。
 private PersonRecognitionResult recognizePerson(byte[] data){
  boolean face=hasPersonFace(data);
  boolean body=hasPersonBody(data);
  return new PersonRecognitionResult(face,body);
 }
 private boolean hasPersonFaceOrBody(byte[] data){return recognizePerson(data).personDetected;}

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
  extractJsonBlocks(html,pageUrl,ranked);
  Pattern attr=Pattern.compile("([\\w:-]+)\\s*=\\s*(?:\\\"([^\\\"]*)\\\"|'([^']*)'|([^\\s>]+))");
  Pattern tags=Pattern.compile("<(?:img|source|meta|link|video|a)\\b[^>]*>",Pattern.CASE_INSENSITIVE);
  Matcher tag=tags.matcher(html);
  while(tag.find()&&ranked.size()<1200){
   String raw=tag.group();java.util.Map<String,String> a=new java.util.HashMap<>();Matcher m=attr.matcher(raw);
   while(m.find()){String v=m.group(2)!=null?m.group(2):(m.group(3)!=null?m.group(3):m.group(4));a.put(m.group(1).toLowerCase(),v);}
   String meta=(a.getOrDefault("property","")+" "+a.getOrDefault("name","")+" "+a.getOrDefault("rel","")).toLowerCase();
   String lower=raw.toLowerCase();String hrefValue=a.getOrDefault("href","");boolean imageLink=lower.startsWith("<a")&&hrefValue.matches("(?i).*\\\\.(?:jpe?g|png|webp|gif|avif)(?:\\\\?.*)?$");boolean imageTag=lower.startsWith("<img")||lower.startsWith("<source")||lower.startsWith("<video")||imageLink;
   if(!(imageTag||meta.contains("image")||meta.contains("thumbnail")||meta.contains("poster")))continue;
   ArrayList<String> values=new ArrayList<>();
   for(String k:new String[]{"data-src","data-original","data-original-src","data-lazy-src","data-lazy","data-url","data-image","data-img","data-echo","data-cfsrc","data-ks-lazyload","data-actualsrc","data-zoom-image","data-flickity-lazyload","data-bg","data-background","data-poster","src","content","href","poster"})if(a.containsKey(k))values.add(a.get(k));
   for(java.util.Map.Entry<String,String> entry:a.entrySet()){String key=entry.getKey();if(key.startsWith("data-")&&(key.contains("src")||key.contains("image")||key.contains("img")||key.contains("lazy")||key.contains("original")||key.contains("poster")||key.contains("zoom")||key.contains("background")))values.add(entry.getValue());}
   for(String key:new String[]{"srcset","data-srcset"})if(a.containsKey(key))for(String part:a.get(key).split(",")){String[] bits=part.trim().split("\\s+");if(bits.length>0)values.add(bits[0]);}
   String hint=raw+" "+a.getOrDefault("alt","")+" "+a.getOrDefault("title","")+" "+a.getOrDefault("class","")+" "+a.getOrDefault("id","");
   for(String v:values){Set<String> one=new LinkedHashSet<>();addImageCandidate(one,pageUrl,v);for(String url:one)ranked.merge(url,imageRelevance(hint,url),Math::max);}
  }
  Matcher css=Pattern.compile("background(?:-image)?\\s*:[^;{}]{0,240}?url\\(\\s*(['\\\"]?)(.*?)\\1\\s*\\)",Pattern.CASE_INSENSITIVE).matcher(html);
  while(css.find()&&ranked.size()<600){Set<String> one=new LinkedHashSet<>();addImageCandidate(one,pageUrl,css.group(2));for(String url:one)ranked.merge(url,imageRelevance(css.group(),url),Math::max);}
  String scripts=html.replace("\\/","/");
  Matcher jsonImages=Pattern.compile("(?i)[\\\"']([^\\\"'\\s<>]{8,500}\\.(?:jpe?g|png|webp|gif|avif)(?:\\?[^\\\"'\\s<>]*)?)[\\\"']").matcher(scripts);
  while(jsonImages.find()&&ranked.size()<600){Set<String> one=new LinkedHashSet<>();addImageCandidate(one,pageUrl,jsonImages.group(1));for(String url:one)ranked.merge(url,imageRelevance(jsonImages.group(),url),Math::max);}
  // JSON-LD、CMS 与 API 常将无扩展名图片地址放在 image/contentUrl/original 等字段。
  Matcher structured=Pattern.compile("(?is)[\\\"'](?:image|image_url|imageUrl|contentUrl|thumbnailUrl|original|large|full|src|url)[\\\"']\\s*:\\s*[\\\"'](https?://[^\\\"'\\s<>]{8,1500})[\\\"']").matcher(scripts);
  while(structured.find()&&ranked.size()<1800){Set<String> one=new LinkedHashSet<>();addImageCandidate(one,pageUrl,structured.group(1));for(String url:one)ranked.merge(url,imageRelevance(structured.group(),url),Math::max);}
  ArrayList<java.util.Map.Entry<String,Integer>> sorted=new ArrayList<>(ranked.entrySet());
  sorted.sort((a,b)->Integer.compare(b.getValue(),a.getValue()));
  JSONArray out=new JSONArray();for(java.util.Map.Entry<String,Integer> item:sorted){out.put(item.getKey());if(out.length()>=300)break;}return out;
 }
 private void collectJsonImageCandidates(Object node,String pageUrl,java.util.Map<String,Integer> ranked,String parentKey,int depth){
  if(node==null||depth>14)return;
  if(node instanceof JSONObject){
   JSONObject obj=(JSONObject)node;java.util.Iterator<String> keys=obj.keys();
   while(keys.hasNext()){String key=keys.next();String lower=key.toLowerCase(java.util.Locale.ROOT);Object value=obj.opt(key);
    boolean imageContext=lower.matches("(?s).*(image|photo|picture|media|thumbnail|poster|cover|avatar|src|original|large|full|contenturl|fileurl).*");
    collectJsonImageCandidates(value,pageUrl,ranked,lower,depth+1);
   }
  }else if(node instanceof JSONArray){
   JSONArray arr=(JSONArray)node;for(int i=0;i<arr.length()&&i<5000;i++)collectJsonImageCandidates(arr.opt(i),pageUrl,ranked,parentKey,depth+1);
  }else if(node instanceof String){
   String value=((String)node).trim();String key=String.valueOf(parentKey).toLowerCase(java.util.Locale.ROOT);
   boolean imageKey=key.matches("(?s).*(image|photo|picture|media|thumbnail|poster|cover|avatar|src|original|large|full|contenturl|fileurl).*");
   boolean imageUrl=value.matches("(?is)^https?://[^\\s<>\\\"']{8,2000}\\.(?:jpe?g|png|webp|gif|avif|bmp)(?:[?#].*)?$");
   if(imageKey||imageUrl){Set<String> one=new LinkedHashSet<>();addImageCandidate(one,pageUrl,value);for(String url:one)ranked.merge(url,imageRelevance(parentKey,url),Math::max);}
  }
 }
 private void extractJsonBlocks(String text,String pageUrl,java.util.Map<String,Integer> ranked){
  if(text==null||text.isEmpty())return;
  String trimmed=text.trim();
  if(trimmed.startsWith("{")||trimmed.startsWith("[")){
   try{Object root=new org.json.JSONTokener(trimmed).nextValue();collectJsonImageCandidates(root,pageUrl,ranked,"",0);}catch(Exception ignored){}
  }
  Matcher scripts=Pattern.compile("(?is)<script\\b[^>]*>(.*?)</script>").matcher(text);
  int count=0;while(scripts.find()&&count++<80){String block=scripts.group(1).trim();if(block.startsWith("{")||block.startsWith("[")){try{Object root=new org.json.JSONTokener(block).nextValue();collectJsonImageCandidates(root,pageUrl,ranked,"",0);}catch(Exception ignored){}}}
 }
 private void addImageCandidate(Set<String> found,String pageUrl,String value){
  if(value==null)return;String v=value.trim().replace("&amp;","&");
  if(v.isEmpty()||v.startsWith("data:")||v.startsWith("blob:")||v.startsWith("javascript:"))return;
  try{URL u=new URL(new URL(pageUrl),v);String protocol=u.getProtocol();if("https".equalsIgnoreCase(protocol)||"http".equalsIgnoreCase(protocol))found.add(u.toString());}catch(Exception ignored){}
 }
 // 页面线索评分：优先深入相册、写真集、作品集和分页，不离开用户添加的网址主站。
 private int crawlPageRelevance(String text){
  String v=String.valueOf(text).toLowerCase();int score=0;
  for(String k:new String[]{"gallery","album","photo","photos","photobook","picture","image","model","portrait","cosplay","coser","gravure","写真","写真集","相册","图集","作品","模特","写真馆"})if(v.contains(k))score+=8;
  for(String k:new String[]{"page=","/page/","/album/","/gallery/","/photo/","/photos/","/picture/","/works/"})if(v.contains(k))score+=5;
  for(String k:new String[]{"login","logout","register","signup","privacy","terms","contact","cart","checkout","search","javascript:"})if(v.contains(k))score-=20;
  return score;
 }
 private ArrayList<String> discoverImagePages(String html,String pageUrl){
  java.util.Map<String,Integer> found=new java.util.HashMap<>();
  Pattern links=Pattern.compile("(?is)<a\\b([^>]*)>(.*?)</a>");
  Matcher m=links.matcher(html);
  Pattern href=Pattern.compile("href\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))",Pattern.CASE_INSENSITIVE);
  String host="";try{host=new URL(pageUrl).getHost().toLowerCase();}catch(Exception ignored){}
  while(m.find()&&found.size()<240){
   String tag=m.group(1);String linkText=m.group(2).replaceAll("<[^>]+>"," ");
   Matcher h=href.matcher(tag);if(!h.find())continue;
   String raw=h.group(1)!=null?h.group(1):(h.group(2)!=null?h.group(2):h.group(3));
   try{
    URL u=new URL(new URL(pageUrl),raw);String path=u.getPath().toLowerCase();
    if(path.matches(".*(?:eula|terms?|privacy|policy|cookie|dmca|contact|about|login|logout)(?:[-_/].*|$)"))continue;
    if(!("https".equalsIgnoreCase(u.getProtocol())||"http".equalsIgnoreCase(u.getProtocol())))continue;
    if(!u.getHost().equalsIgnoreCase(host))continue;
    if(path.matches(".*\\.(?:jpe?g|png|webp|gif|avif|svg|pdf|zip|mp4|mp3|css|js|woff2?)(?:$).*"))continue;
    if(path.matches(".*/(?:login|logout|register|signup|cart|checkout|account|search)(?:/.*)?"))continue;
    String target=u.getProtocol()+"://"+u.getAuthority()+u.getPath()+(u.getQuery()==null?"":"?"+u.getQuery());
    int score=crawlPageRelevance(tag+" "+linkText+" "+target);
    if(score<=0){int depth=target.split("/").length;score=depth<=6?3:1;}
    if(!target.toLowerCase().matches(".*(?:\\.pdf|\\.zip|\\.mp4|\\.mp3|\\.css|\\.js)(?:$|\\?).*"))found.merge(target,score,Math::max);
   }catch(Exception ignored){}
  }
  // 同站 iframe 也可能承载相册或图片列表。
  Pattern frames=Pattern.compile("<iframe\\b[^>]*\\bsrc\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))",Pattern.CASE_INSENSITIVE);
  Matcher fm=frames.matcher(html);
  while(fm.find()&&found.size()<280){
   String raw=fm.group(1)!=null?fm.group(1):(fm.group(2)!=null?fm.group(2):fm.group(3));
   try{URL u=new URL(new URL(pageUrl),raw);if(u.getHost().equalsIgnoreCase(host)&&("http".equalsIgnoreCase(u.getProtocol())||"https".equalsIgnoreCase(u.getProtocol()))){String target=u.toString();int score=crawlPageRelevance(target)+4;if(score>0)found.merge(target,score,Math::max);}}catch(Exception ignored){}
  }
  ArrayList<java.util.Map.Entry<String,Integer>> sorted=new ArrayList<>(found.entrySet());
  sorted.sort((a,b)->Integer.compare(b.getValue(),a.getValue()));
  ArrayList<String> out=new ArrayList<>();for(java.util.Map.Entry<String,Integer> e:sorted){out.add(e.getKey());if(out.size()>=120)break;}return out;
 }
 private String downloadHtmlPage(String pageUrl){return downloadHtmlPage(pageUrl,null);}
 private String downloadHtmlPage(String pageUrl,String referer){
  HttpURLConnection c=null;
  try{
   URL u=new URL(pageUrl);if(!"https".equalsIgnoreCase(u.getProtocol())&&!"http".equalsIgnoreCase(u.getProtocol()))return null;
   c=(HttpURLConnection)u.openConnection();c.setConnectTimeout(6000);c.setReadTimeout(7000);c.setInstanceFollowRedirects(true);
   c.setRequestProperty("User-Agent","Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36");
   c.setRequestProperty("Accept","text/html,application/xhtml+xml,application/json,application/ld+json,text/javascript,*/*;q=0.8");
   c.setRequestProperty("Accept-Language","ja-JP,ja;q=0.9,en-US;q=0.8,zh-CN;q=0.7");
   if(referer!=null&&!referer.isEmpty())c.setRequestProperty("Referer",referer);
   String pageCookie=CookieManager.getInstance().getCookie(pageUrl);if(pageCookie!=null&&!pageCookie.isEmpty())c.setRequestProperty("Cookie",pageCookie);
   int status=c.getResponseCode();String type=c.getContentType();
   backgroundLog("ai-crawler-page","url="+pageUrl+" status="+status+" type="+type);
   if(status<200||status>=300||type==null||(!type.toLowerCase().contains("html")&&!type.toLowerCase().contains("xhtml")&&!type.toLowerCase().contains("json")&&!type.toLowerCase().contains("javascript")))return null;
   InputStream in=c.getInputStream();java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();byte[] buf=new byte[8192];int n;
   while((n=in.read(buf))!=-1){if(bytes.size()+n>2*1024*1024)break;bytes.write(buf,0,n);}in.close();
   return new String(bytes.toByteArray(),"UTF-8");
  }catch(Exception e){backgroundLog("ai-crawler-page-error","url="+pageUrl+" error="+e.getClass().getSimpleName()+":"+e.getMessage());return null;}
  finally{if(c!=null)c.disconnect();}
 }
 // 自适应多页爬取：从入口页扩展到同站高相关相册/分页，边抓取边累计候选；
 // 人脸与人体姿态识别仍在图片落盘前执行，识别反馈决定继续尝试后续候选。
 // 将动态页面当前视口中真实图片元素/背景元素的可见区域截图并裁剪；只保存独立区域，不保存整页。
 private void captureCrawlerScreenshotRegions(String pageUrl,String json){
  if(pageUrl==null||json==null||crawlerWebView==null)return;
  try{
   JSONArray regions=new JSONArray(json);
   mainHandler.post(()->{
    WebView view=crawlerWebView;if(view==null||view.getWidth()<2||view.getHeight()<2)return;
    Bitmap frame=null;
    try{
     frame=Bitmap.createBitmap(view.getWidth(),view.getHeight(),Bitmap.Config.ARGB_8888);
     android.graphics.Canvas canvas=new android.graphics.Canvas(frame);view.draw(canvas);
     final Bitmap captured=frame;
     float density=getResources().getDisplayMetrics().density;
     int accepted=0;
     for(int i=0;i<regions.length()&&accepted<10;i++){
      JSONObject r=regions.optJSONObject(i);if(r==null)continue;
      float x=(float)r.optDouble("x",-1)*density,y=(float)r.optDouble("y",-1)*density;
      float w=(float)r.optDouble("w",0)*density,h=(float)r.optDouble("h",0)*density;
      int left=Math.max(0,Math.round(x)),top=Math.max(0,Math.round(y));
      int right=Math.min(captured.getWidth(),Math.round(x+w)),bottom=Math.min(captured.getHeight(),Math.round(y+h));
      if(right-left<100||bottom-top<100||(long)(right-left)*(bottom-top)<18000)continue;
      if((double)(right-left)/(bottom-top)>3.2||(double)(right-left)/(bottom-top)<0.28)continue;
      Bitmap crop=Bitmap.createBitmap(captured,left,top,right-left,bottom-top);
      java.io.ByteArrayOutputStream outBytes=new java.io.ByteArrayOutputStream();crop.compress(Bitmap.CompressFormat.JPEG,91,outBytes);crop.recycle();
      byte[] data=outBytes.toByteArray();if(data.length<4000)continue;
      String hash=sha256Hex(data);if(!screenshotCropHashes.add(hash))continue;
      accepted++;
      backgroundExecutor.execute(()->{
       android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
       try{
        PersonRecognitionResult result=recognizePerson(data);
        if(!result.personDetected){saveRejectedRecognitionImage(data,".jpg");backgroundLog("screenshot-crop-no-person","hash="+hash+" page="+pageUrl);return;}
        File dir=backgroundCacheDir();if(!dir.exists())dir.mkdirs();String name=hash+".jpg";File target=new File(dir,name);
        if(!target.exists())try(FileOutputStream stream=new FileOutputStream(target)){stream.write(data);}
        String synthetic="screenshot://"+hash;
        getSharedPreferences("image_cache_index",MODE_PRIVATE).edit().putString("image:"+synthetic,name).putString("screenshot:"+hash,name).putString(pageUrl,name).apply();
        backgroundLog("screenshot-crop-saved","hash="+hash+" bytes="+data.length+" page="+pageUrl);
        runOnUiThread(()->{if(webView!=null)webView.evaluateJavascript("window.__bgImageCached&&window.__bgImageCached("+JSONObject.quote(synthetic)+","+JSONObject.quote(pageUrl)+",true);",null);});
       }catch(Exception e){backgroundLog("screenshot-crop-error","hash="+hash+" error="+e.getClass().getSimpleName());}
      });
     }
     backgroundLog("screenshot-regions-captured","page="+pageUrl+" regions="+regions.length()+" queued="+accepted);
    }catch(Exception e){backgroundLog("screenshot-frame-error","page="+pageUrl+" error="+e.getClass().getSimpleName());}
    finally{if(frame!=null&&!frame.isRecycled())frame.recycle();}
   });
  }catch(Exception e){backgroundLog("screenshot-regions-parse-error","page="+pageUrl+" error="+e.getClass().getSimpleName());}
 }
 private String sha256Hex(byte[] data)throws Exception{
  byte[] digest=MessageDigest.getInstance("SHA-256").digest(data);StringBuilder out=new StringBuilder();
  for(byte b:digest)out.append(String.format("%02x",b));return out.toString();
 }
 // 隐藏 WebView 动态渲染：执行页面原有脚本，并通过分段滚动触发懒加载。
 // 不模拟点击、不提交表单、不绕过登录或站点访问控制。
 private String renderPageForCrawler(String pageUrl){
  synchronized(crawlerLock){
   final java.util.concurrent.CountDownLatch latch=new java.util.concurrent.CountDownLatch(1);
   final String[] result=new String[]{null};
   runOnUiThread(()->{
    if(crawlerWebView==null){latch.countDown();return;}
    crawlerNetworkImages.clear();crawlerNetworkApis.clear();
    try{
     crawlerWebView.setVisibility(View.VISIBLE);
     crawlerWebView.stopLoading();
     crawlerWebView.setWebViewClient(new WebViewClient(){
      @Override public WebResourceResponse shouldInterceptRequest(WebView view,WebResourceRequest request){
       try{
        String resource=request.getUrl().toString(),lower=resource.toLowerCase();
        String accept=request.getRequestHeaders()==null?"":String.valueOf(request.getRequestHeaders().get("Accept")).toLowerCase();
        if(accept.contains("image/")||lower.matches("(?is).*\\.(?:jpe?g|png|webp|gif|avif|bmp|svg)(?:[?#].*)?$"))crawlerNetworkImages.add(resource);
        else if(accept.contains("application/json")||accept.contains("text/json")||lower.matches("(?is).*(?:\\.json(?:[?#].*)?|/api(?:/|\\?|$).*|/graphql(?:[/?].*)?|/ajax(?:/|\\?|$).*|/wp-json(?:/|\\?).*)"))crawlerNetworkApis.add(resource);
       }catch(Exception ignored){}
       return super.shouldInterceptRequest(view,request);
      }
      @Override public void onPageFinished(WebView view,String url){
       super.onPageFinished(view,url);
       
       view.evaluateJavascript("(function(){var n=0,limit=18;function capture(){try{var found=[],seen=new Set();function add(e){if(!e||found.length>=24)return;var r=e.getBoundingClientRect(),w=r.width,h=r.height;if(w<110||h<110||r.bottom<0||r.right<0||r.top>innerHeight||r.left>innerWidth)return;var st=getComputedStyle(e),bg=st.backgroundImage;var isImg=e.tagName==='IMG'?(e.currentSrc||e.src):bg&&bg!=='none';if(!isImg)return;var key=[Math.round(r.x),Math.round(r.y),Math.round(w),Math.round(h)].join(':');if(seen.has(key))return;seen.add(key);found.push({x:Math.max(0,r.x),y:Math.max(0,r.y),w:Math.min(w,innerWidth-Math.max(0,r.x)),h:Math.min(h,innerHeight-Math.max(0,r.y))});}document.querySelectorAll('img,[style*=background]').forEach(add);document.querySelectorAll('[class*=photo],[class*=gallery],[class*=image],[class*=bg]').forEach(add);if(window.CrawlerCapture&&found.length)CrawlerCapture.captureImageRegions(location.href,JSON.stringify(found));}catch(e){}}function step(){var h=Math.max(document.body?document.body.scrollHeight:0,document.documentElement?document.documentElement.scrollHeight:0);window.scrollTo(0,Math.min(h,(n+1)*Math.max(500,window.innerHeight*0.82)));setTimeout(capture,180);n++;if(n<limit)setTimeout(step,520);else setTimeout(function(){window.scrollTo(0,0);capture();},520);}step();})()",null);
       mainHandler.postDelayed(()->{
        try{
         view.evaluateJavascript("(function(){var u=new Set();function add(x){if(x&&typeof x==='string'&&/^https?:/i.test(x))u.add(x);}try{document.querySelectorAll('img').forEach(e=>{add(e.currentSrc);add(e.src);});document.querySelectorAll('source').forEach(e=>{add(e.src);});document.querySelectorAll('video').forEach(e=>{add(e.poster);});document.querySelectorAll('[style*=background],[class*=bg],[id*=bg],[class*=photo],[class*=gallery],[class*=image]').forEach((e,i)=>{if(i>=500)return;var b=getComputedStyle(e).backgroundImage;if(b&&b!=='none'){var m=b.matchAll(/url\\(['\\x22]?([^'\\x22)]+)['\\x22]?\\)/g);for(var x of m)add(x[1]);}});performance.getEntriesByType('resource').forEach(e=>{if(/\\.(jpe?g|png|webp|gif|avif)(?:[?#]|$)/i.test(e.name))add(e.name);});}catch(e){}return JSON.stringify({html:document.documentElement?document.documentElement.outerHTML:'',urls:Array.from(u)});})()",value->{
          try{
           Object decoded=new org.json.JSONTokener(value).nextValue();
           if(decoded instanceof String){
            JSONObject payload=new JSONObject((String)decoded);String html=payload.optString("html","");
            JSONArray urls=payload.optJSONArray("urls");
            if(urls!=null)for(int i=0;i<urls.length();i++){
             String u=urls.optString(i,"");if(u.startsWith("http://")||u.startsWith("https://"))html+="<img src=\""+u.replace("&","&amp;").replace("\"","&quot;")+"\">";
            }
            for(String u:crawlerNetworkImages)if(u.startsWith("http://")||u.startsWith("https://"))html+="<img src=\""+u.replace("&","&amp;").replace("\"","&quot;")+"\">";
            for(String u:crawlerNetworkApis)if(u.startsWith("http://")||u.startsWith("https://"))html+="<meta name=\"lifenav-api\" content=\""+u.replace("&","&amp;").replace("\"","&quot;")+"\">";
            result[0]=html;
           }
          }catch(Exception e){backgroundLog("ai-crawler-render-error","url="+pageUrl+" error="+e.getMessage());}
          latch.countDown();
         });
        }catch(Exception e){latch.countDown();}
       },11200);
      }
     });
     crawlerWebView.loadUrl(pageUrl);
    }catch(Exception e){backgroundLog("ai-crawler-render-start-error","url="+pageUrl+" error="+e.getMessage());latch.countDown();}
   });
   try{if(!latch.await(24,TimeUnit.SECONDS))backgroundLog("ai-crawler-render-timeout","url="+pageUrl+" waitMs=14000");}
   catch(InterruptedException e){Thread.currentThread().interrupt();}
   finally{runOnUiThread(()->{if(crawlerWebView!=null)crawlerWebView.setVisibility(View.GONE);});}
   return result[0];
  }
 }
 // 先用 HTTP Range 读取图片文件头，尽可能在完整下载前判断方向；Range 不可用或文件头不足时继续正常下载，避免误杀。
 private int[] probeImageDimensions(String imageUrl,String pageUrl){
  HttpURLConnection probe=null;
  try{
   URL u=new URL(imageUrl);if(!"https".equalsIgnoreCase(u.getProtocol())&&!"http".equalsIgnoreCase(u.getProtocol()))return null;
   probe=(HttpURLConnection)u.openConnection();probe.setConnectTimeout(4000);probe.setReadTimeout(5000);probe.setInstanceFollowRedirects(true);
   probe.setRequestProperty("Range","bytes=0-131071");probe.setRequestProperty("User-Agent","Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131 Mobile Safari/537.36");
   probe.setRequestProperty("Accept","image/*");if(pageUrl!=null&&pageUrl.startsWith("http"))probe.setRequestProperty("Referer",pageUrl);
   int status=probe.getResponseCode();String type=probe.getContentType()==null?"":probe.getContentType().toLowerCase();
   if(status<200||status>=300||!type.startsWith("image/"))return null;
   try(InputStream in=probe.getInputStream()){
    java.io.ByteArrayOutputStream head=new java.io.ByteArrayOutputStream();byte[] buf=new byte[8192];int n;
    while((n=in.read(buf))!=-1){int take=Math.min(n,131072-head.size());if(take>0)head.write(buf,0,take);if(head.size()>=131072)break;}
    byte[] header=head.toByteArray();if(header.length<16)return null;
    BitmapFactory.Options bounds=new BitmapFactory.Options();bounds.inJustDecodeBounds=true;BitmapFactory.decodeByteArray(header,0,header.length,bounds);
    if(bounds.outWidth>0&&bounds.outHeight>0)return new int[]{bounds.outWidth,bounds.outHeight};
   }
  }catch(Exception e){backgroundLog("image-preflight-unavailable","url="+imageUrl+" error="+e.getClass().getSimpleName());}
  finally{if(probe!=null)probe.disconnect();}
  return null;
 }
 // 从 robots.txt 和常见 sitemap 入口发现深层页面；只读取公开站点地图，不绕过访问控制。
 private ArrayList<String> discoverSitemapPages(String pageUrl){
  LinkedHashSet<String> sitemapUrls=new LinkedHashSet<>();
  LinkedHashSet<String> pageUrls=new LinkedHashSet<>();
  ArrayList<String> queue=new ArrayList<>();
  try{
   URL base=new URL(pageUrl);String scheme=base.getProtocol(),authority=base.getAuthority();
   String host=base.getHost().toLowerCase();String rootHost=host.startsWith("www.")?host.substring(4):host;
   String origin=scheme+"://"+authority;
   queue.add(origin+"/robots.txt");
   queue.add(origin+"/sitemap.xml");queue.add(origin+"/sitemap_index.xml");queue.add(origin+"/wp-sitemap.xml");
   for(int qi=0;qi<queue.size()&&qi<8;qi++){
    String resource=queue.get(qi);if(!sitemapUrls.add(resource))continue;
    HttpURLConnection c=null;
    try{
     URL u=new URL(resource);c=(HttpURLConnection)u.openConnection();c.setConnectTimeout(4000);c.setReadTimeout(5000);c.setInstanceFollowRedirects(true);
     c.setRequestProperty("User-Agent","Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131 Mobile Safari/537.36");
     c.setRequestProperty("Accept","text/plain,application/xml,text/xml,*/*");
     int status=c.getResponseCode();if(status<200||status>=300)continue;
     try(InputStream in=c.getInputStream()){
      java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();byte[] buf=new byte[8192];int n;
      while((n=in.read(buf))!=-1){if(bytes.size()+n>2*1024*1024)break;bytes.write(buf,0,n);}
      String body=new String(bytes.toByteArray(),"UTF-8");
      Matcher sm=Pattern.compile("(?im)^\\s*Sitemap:\\s*(https?://\\S+)").matcher(body);
      while(sm.find()&&queue.size()<8)queue.add(sm.group(1).trim());
      Matcher loc=Pattern.compile("(?is)<loc>\\s*(.*?)\\s*</loc>").matcher(body);
      while(loc.find()){
       String value=loc.group(1).replace("&amp;","&").replace("&quot;","\\\"").trim();
       try{
        URL target=new URL(value);String th=target.getHost().toLowerCase();
        if(!("http".equalsIgnoreCase(target.getProtocol())||"https".equalsIgnoreCase(target.getProtocol())))continue;
        if(!(th.equals(rootHost)||th.endsWith("."+rootHost)||rootHost.endsWith("."+th)))continue;
        String clean=target.toString().replaceAll("#.*$","");
        if(clean.toLowerCase().matches(".*(?:sitemap[^/]*\\.xml)(?:\\?.*)?$")){if(queue.size()<8)queue.add(clean);}
        else if(pageUrls.size()<500)pageUrls.add(clean);
       }catch(Exception ignored){}
      }
     }
    }catch(Exception e){backgroundLog("ai-crawler-sitemap-error","url="+resource+" error="+e.getClass().getSimpleName());}
    finally{if(c!=null)c.disconnect();}
   }
  }catch(Exception e){backgroundLog("ai-crawler-sitemap-error","error="+e.getClass().getSimpleName());}
  ArrayList<String> out=new ArrayList<>(pageUrls);
  backgroundLog("ai-crawler-sitemap-found","pages="+out.size()+" resources="+sitemapUrls.size());
  return out;
 }
 private void fetchImages(String pageUrl,String requestId){
  String requestKey=pageUrl==null?"":pageUrl.trim().replaceAll("#.*$","");
  if(requestKey.isEmpty())return;
  android.content.SharedPreferences crawlState=getSharedPreferences("crawler_state",MODE_PRIVATE);
  long nextAllowed=crawlState.getLong("next:"+requestKey,0L);
  if(System.currentTimeMillis()<nextAllowed){
   backgroundLog("ai-crawler-cooldown-skip","url="+requestKey+" remainingMs="+(nextAllowed-System.currentTimeMillis()));
   runOnUiThread(()->{if(webView!=null){String id=requestId.replaceAll("[^a-zA-Z0-9_-]","");webView.evaluateJavascript("window.__bgCandidates&&window.__bgCandidates('"+id+"','[]');",null);}});
   return;
  }
  if(!activeCrawlerRequests.add(requestKey)){
   backgroundLog("ai-crawler-duplicate-skip","url="+requestKey+" requestId="+requestId);
   runOnUiThread(()->{if(webView!=null){String id=requestId.replaceAll("[^a-zA-Z0-9_-]","");webView.evaluateJavascript("window.__bgCandidates&&window.__bgCandidates('"+id+"','[]');",null);}});
   return;
  }
  crawlerExecutor.execute(()->{
   android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
   JSONArray images=new JSONArray();
   long started=System.currentTimeMillis();
   try{
    LinkedHashSet<String> visited=new LinkedHashSet<>();
    ArrayList<String> frontier=new ArrayList<>();frontier.add(requestKey);
    ArrayList<String> sitemapPages=discoverSitemapPages(requestKey);
    for(String sitemapPage:sitemapPages)if(!sitemapPage.equals(requestKey)&&!frontier.contains(sitemapPage)&&frontier.size()<120)frontier.add(sitemapPage);
    java.util.LinkedHashMap<String,Integer> candidates=new java.util.LinkedHashMap<>();
    android.content.SharedPreferences imageState=getSharedPreferences("image_cache_index",MODE_PRIVATE);
    long deadline=started+300000;int pages=0,renderAttempts=0;
    while(!frontier.isEmpty()&&pages<60&&System.currentTimeMillis()<deadline&&candidates.size()<2500){
     String current=frontier.remove(0);if(current==null||!visited.add(current))continue;pages++;
     backgroundLog("ai-crawler-visit","page="+pages+" url="+current);
     String html=downloadHtmlPage(current);if(html==null)html="";
     JSONArray extracted=extractImages(html,current);
     // 先处理静态HTML；只有候选不足时才启动昂贵的WebView动态渲染。
     if(extracted.length()<45&&renderAttempts<24&&System.currentTimeMillis()<deadline){
      renderAttempts++;String rendered=renderPageForCrawler(current);
      if(rendered!=null&&!rendered.isEmpty()){
       html=html+" "+rendered;
       Matcher apiResources=Pattern.compile("(?is)<meta\\s+name=\"lifenav-api\"\\s+content=\"([^\" ]+)\"").matcher(rendered);
       int apiFetched=0;
       while(apiResources.find()&&apiFetched<12){
        String apiUrl=apiResources.group(1).replace("&amp;","&");
        String apiBody=downloadHtmlPage(apiUrl,current);
        if(apiBody!=null){html=html+" "+apiBody;JSONArray apiImages=extractImages(apiBody,apiUrl);for(int ai=0;ai<apiImages.length()&&candidates.size()<2200;ai++){String image=apiImages.optString(ai,"");if(!image.isEmpty()&&!candidates.containsKey(image)){String known=imageState.getString("image:"+image,null);if(known==null||!new File(backgroundCacheDir(),known).isFile())if(!"rejected".equals(imageState.getString("rejected:"+image,null)))candidates.put(image,imageRelevance(apiBody.substring(0,Math.min(500,apiBody.length())),image));}}apiFetched++;}
       }
       backgroundLog("ai-crawler-render-success","url="+current+" renderedChars="+rendered.length()+" networkImages="+crawlerNetworkImages.size()+" apiResources="+apiFetched);
       extracted=extractImages(html,current);
      }
     }
     if(html.isEmpty()&&extracted.length()==0)continue;
     int skippedKnown=0;
     for(int i=0;i<extracted.length()&&candidates.size()<2200;i++){
      String image=extracted.optString(i,"");if(image.isEmpty())continue;
      String known=imageState.getString("image:"+image,null);
      if(known!=null&&new File(backgroundCacheDir(),known).isFile()){skippedKnown++;continue;}
      if("rejected".equals(imageState.getString("rejected:"+image,null))){skippedKnown++;continue;}
      candidates.put(image,imageRelevance("",image));
     }
     ArrayList<String> next=discoverImagePages(html,current);
     for(String link:next)if(!visited.contains(link)&&!frontier.contains(link)&&frontier.size()<120)frontier.add(link);
     frontier.sort((a,b)->Integer.compare(crawlPageRelevance(b),crawlPageRelevance(a)));
     backgroundLog("ai-crawler-progress","pages="+pages+" candidates="+candidates.size()+" knownSkipped="+skippedKnown+" discovered="+next.size()+" queued="+frontier.size());
    }
    ArrayList<java.util.Map.Entry<String,Integer>> rankedCandidates=new ArrayList<>(candidates.entrySet());rankedCandidates.sort((a,b)->Integer.compare(b.getValue(),a.getValue()));for(java.util.Map.Entry<String,Integer> candidate:rankedCandidates){images.put(candidate.getKey());if(images.length()>=1800)break;}
   }catch(Exception e){
    backgroundLog("ai-crawler-task-error","url="+requestKey+" error="+e.getClass().getSimpleName()+":"+e.getMessage());
   }finally{
    activeCrawlerRequests.remove(requestKey);
    long finishedAt=System.currentTimeMillis();
    // 候选结果不等于成功入库：仅本次无候选时短暂冷却；成功入库的长冷却由图片下载成功路径单独设置。
    long cooldown=images.length()>0?10L*60L*1000L:3L*60L*1000L;
    getSharedPreferences("crawler_state",MODE_PRIVATE).edit().putLong("next:"+requestKey,finishedAt+cooldown).apply();
    backgroundLog("ai-crawler-cooldown-set","url="+requestKey+" cooldownMs="+cooldown);
    backgroundLog("ai-crawler-finished","url="+requestKey+" candidates="+images.length()+" elapsedMs="+(finishedAt-started));
    final String json=images.toString();
    runOnUiThread(()->{if(webView!=null){String id=requestId.replaceAll("[^a-zA-Z0-9_-]","");webView.evaluateJavascript("window.__bgCandidates&&window.__bgCandidates('"+id+"',"+JSONObject.quote(json)+");",null);}});
   }
  });
 }

 private final Set<String> previewCapturedCandidates=java.util.concurrent.ConcurrentHashMap.newKeySet();
 private void capturePreviewPage(WebView view,String pageUrl){
  if(view==null||pageUrl==null||(!pageUrl.startsWith("https://")&&!pageUrl.startsWith("http://")))return;
  String script="(function(){try{if(window.__lifeNavCaptureInstalled)return;window.__lifeNavCaptureInstalled=true;var sent=new Set();function scan(){try{var found=new Set();function add(v){if(!v||typeof v!=='string')return;v=v.trim();if(!v||v.length>3000||/^(data:|blob:|javascript:)/i.test(v))return;try{var u=new URL(v,location.href);if(u.protocol==='http:'||u.protocol==='https:')found.add(u.href);}catch(e){}}function srcset(v){if(!v)return;v.split(',').forEach(function(p){add(p.trim().split(/\\s+/)[0]);});}document.querySelectorAll('img').forEach(function(e){['currentSrc','src'].forEach(function(k){try{add(e[k]);}catch(x){}});['src','data-src','data-original','data-original-src','data-lazy-src','data-lazy','data-url','data-image','data-img','data-echo','data-cfsrc','data-ks-lazyload','data-actualsrc','data-zoom-image','data-flickity-lazyload'].forEach(function(k){add(e.getAttribute(k));});srcset(e.getAttribute('srcset'));srcset(e.getAttribute('data-srcset'));});document.querySelectorAll('picture source,source').forEach(function(e){add(e.src);add(e.getAttribute('src'));srcset(e.srcset);srcset(e.getAttribute('srcset'));});document.querySelectorAll('video').forEach(function(e){add(e.poster);add(e.getAttribute('data-poster'));});document.querySelectorAll('meta[property*=image i],meta[name*=image i],meta[property*=thumbnail i],meta[name*=thumbnail i]').forEach(function(e){add(e.content);});document.querySelectorAll('a[href]').forEach(function(e){var h=e.href;if(/\\.(jpe?g|png|webp|gif|avif)(?:[?#]|$)/i.test(h))add(h);});var nodes=document.querySelectorAll('[style*=background],[class*=bg],[id*=bg],[class*=photo],[class*=gallery],[class*=image]');for(var i=0;i<Math.min(nodes.length,600);i++){var b=getComputedStyle(nodes[i]).backgroundImage;if(b&&b!=='none'){var m=b.matchAll(/url\\(['\\x22]?([^'\\x22)]+)['\\x22]?\\)/g);for(var x of m)add(x[1]);}}performance.getEntriesByType('resource').forEach(function(e){if(/\\.(jpe?g|png|webp|gif|avif)(?:[?#]|$)/i.test(e.name))add(e.name);});var batch=[];found.forEach(function(u){if(!sent.has(u)&&batch.length<120){sent.add(u);batch.push(u);}});if(batch.length&&window.AndroidBridge&&AndroidBridge.cachePreviewImages)AndroidBridge.cachePreviewImages(location.href,JSON.stringify(batch));}catch(e){}}var timer;window.addEventListener('scroll',function(){clearTimeout(timer);timer=setTimeout(scan,900);},{passive:true});window.addEventListener('load',function(){setTimeout(scan,500);},{once:true});if(window.MutationObserver){var mo=new MutationObserver(function(){clearTimeout(timer);timer=setTimeout(scan,1600);});mo.observe(document.documentElement,{childList:true,subtree:true,attributes:true,attributeFilter:['src','srcset','style','data-src','data-original']});}setTimeout(scan,700);setTimeout(scan,2600);}catch(e){}})();";
  try{view.evaluateJavascript(script,null);}catch(Exception e){backgroundLog("preview-capture-inject-error","url="+pageUrl+" error="+e.getClass().getSimpleName());}
 }
 private int dp(float value){return (int)(value*getResources().getDisplayMetrics().density+0.5f);}
 private void setupAndroidPreview(){
  previewContainer=new FrameLayout(this);previewContainer.setVisibility(View.GONE);previewContainer.setBackgroundColor(android.graphics.Color.rgb(9,15,29));
  LinearLayout column=new LinearLayout(this);column.setOrientation(LinearLayout.VERTICAL);previewContainer.addView(column,new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT));
  LinearLayout bar=new LinearLayout(this);bar.setGravity(Gravity.CENTER_VERTICAL);bar.setPadding(dp(14),dp(8),dp(14),dp(8));bar.setBackgroundColor(android.graphics.Color.rgb(17,28,48));
  previewTitle=new TextView(this);previewTitle.setTextColor(android.graphics.Color.WHITE);previewTitle.setTextSize(16);previewTitle.setSingleLine(true);previewTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);bar.addView(previewTitle,new LinearLayout.LayoutParams(0,dp(44),1));
  Button refresh=new Button(this);refresh.setText("刷新");refresh.setTextSize(13);refresh.setOnClickListener(v->{if(previewWebView!=null){previewWebView.stopLoading();previewWebView.reload();}});bar.addView(refresh,new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,dp(44)));   Button close=new Button(this);close.setText("关闭预览");close.setTextSize(13);close.setOnClickListener(v->closeAndroidPreview());bar.addView(close,new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,dp(44)));
  column.addView(bar,new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT));
  previewWebView=new WebView(this);WebSettings ps=previewWebView.getSettings();ps.setJavaScriptEnabled(true);ps.setDomStorageEnabled(true);ps.setDatabaseEnabled(true);ps.setLoadsImagesAutomatically(true);ps.setLoadWithOverviewMode(true);ps.setUseWideViewPort(true);ps.setSupportZoom(true);ps.setBuiltInZoomControls(true);ps.setDisplayZoomControls(false);ps.setSupportMultipleWindows(false);ps.setBlockNetworkLoads(false);ps.setBlockNetworkImage(false);ps.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);ps.setUserAgentString("Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131 Mobile Safari/537.36");
  CookieManager.getInstance().setAcceptCookie(true);CookieManager.getInstance().setAcceptThirdPartyCookies(previewWebView,true);
  previewWebView.setWebViewClient(new WebViewClient(){@Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest r){String scheme=r.getUrl().getScheme();if("http".equalsIgnoreCase(scheme)||"https".equalsIgnoreCase(scheme))return false;openExternal(r.getUrl());return true;}@Override public void onPageFinished(WebView view,String url){super.onPageFinished(view,url);mainHandler.postDelayed(()->capturePreviewPage(view,url),1200);}@Override public void onReceivedError(WebView view,WebResourceRequest request,android.webkit.WebResourceError error){super.onReceivedError(view,request,error);if(request.isForMainFrame())backgroundLog("preview-load-error","url="+request.getUrl()+" code="+error.getErrorCode()+" description="+error.getDescription());}});
  column.addView(previewWebView,new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,0,1));
  rootLayout.addView(previewContainer,new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT));
 }
 private void showAndroidPreview(String title,String url){if(url==null||(!url.startsWith("https://")&&!url.startsWith("http://")))return;previewTitle.setText(title==null||title.trim().isEmpty()?url:title);previewContainer.setVisibility(View.VISIBLE);previewContainer.bringToFront();previewWebView.stopLoading();previewWebView.loadUrl(url);}
 private void closeAndroidPreview(){if(previewWebView!=null){previewWebView.stopLoading();previewWebView.loadUrl("about:blank");}if(previewContainer!=null)previewContainer.setVisibility(View.GONE);}
 @Override protected void onCreate(Bundle state){
  super.onCreate(state);backgroundCacheDir().mkdirs();new File(backgroundCacheDir(),"未通过识别").mkdirs();webView=new WebView(this);rootLayout=new FrameLayout(this);rootLayout.addView(webView,new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT));setContentView(rootLayout);setupAndroidPreview();crawlerWebView=new WebView(this);crawlerWebView.setAlpha(0f);crawlerWebView.setVisibility(View.GONE);crawlerWebView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);crawlerWebView.setClickable(false);crawlerWebView.setFocusable(false);rootLayout.addView(crawlerWebView,new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT));crawlerWebView.addJavascriptInterface(new Object(){@JavascriptInterface public void captureImageRegions(String pageUrl,String json){captureCrawlerScreenshotRegions(pageUrl,json);}},"CrawlerCapture");WebSettings cs=crawlerWebView.getSettings();cs.setJavaScriptEnabled(true);cs.setDomStorageEnabled(true);cs.setDatabaseEnabled(true);cs.setLoadsImagesAutomatically(true);cs.setBlockNetworkImage(false);cs.setUserAgentString("Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131 Mobile Safari/537.36");CookieManager.getInstance().setAcceptCookie(true);CookieManager.getInstance().setAcceptThirdPartyCookies(crawlerWebView,true);WebSettings s=webView.getSettings();
  s.setJavaScriptEnabled(true);s.setDomStorageEnabled(true);s.setDatabaseEnabled(true);s.setSupportMultipleWindows(true);s.setJavaScriptCanOpenWindowsAutomatically(true);s.setLoadsImagesAutomatically(true);s.setLoadWithOverviewMode(true);s.setUseWideViewPort(true);
  webView.setWebViewClient(new WebViewClient(){@Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest r){Uri u=r.getUrl();String scheme=u.getScheme();if("http".equals(scheme)||"https".equals(scheme)){v.loadUrl(u.toString());return true;}return false;}});
  webView.addJavascriptInterface(new Object(){
   @JavascriptInterface public void openWebPreview(String title,String url){runOnUiThread(()->showAndroidPreview(title,url));}
   @JavascriptInterface public void saveFile(String name,String mime,String base64){try{pendingDownloadName=name;pendingDownloadMime=mime;pendingDownloadBytes=Base64.decode(base64,Base64.DEFAULT);runOnUiThread(()->{Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT);i.addCategory(Intent.CATEGORY_OPENABLE);i.setType(pendingDownloadMime==null||pendingDownloadMime.isEmpty()?"application/octet-stream":pendingDownloadMime);i.putExtra(Intent.EXTRA_TITLE,pendingDownloadName);startActivityForResult(i,2026);});}catch(Exception e){runOnUiThread(()->android.widget.Toast.makeText(MainActivity.this,"准备下载失败",android.widget.Toast.LENGTH_SHORT).show());}}
   @JavascriptInterface public void cacheBackgroundImage(String imageUrl,String pageUrl){
    backgroundExecutor.execute(()->{android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);HttpURLConnection c=null;boolean cachedOk=false;boolean registered=activeImageDownloads.add(imageUrl);if(!registered){backgroundLog("image-duplicate-skip","url="+imageUrl);runOnUiThread(()->{if(webView!=null)webView.evaluateJavascript("window.__bgImageCached&&window.__bgImageCached("+JSONObject.quote(imageUrl)+","+JSONObject.quote(pageUrl)+",false);",null);});return;}String stage="download-start";backgroundLog("image-download-start","image="+imageUrl+" page="+pageUrl);try{android.content.SharedPreferences urlCache=getSharedPreferences("image_cache_index",MODE_PRIVATE);String priorName=urlCache.getString("image:"+imageUrl,null);if("rejected".equals(urlCache.getString("rejected:"+imageUrl,null))){cachedOk=true;backgroundLog("image-known-rejected-skip","url="+imageUrl);runOnUiThread(()->{if(webView!=null)webView.evaluateJavascript("window.__bgImageCached&&window.__bgImageCached("+JSONObject.quote(imageUrl)+","+JSONObject.quote(pageUrl)+",false);",null);});return;}if(priorName!=null){File priorFile=new File(backgroundCacheDir(),priorName);if(priorFile.isFile()){urlCache.edit().putString(pageUrl,priorName).apply();getSharedPreferences("crawler_state",MODE_PRIVATE).edit().putLong("next:"+pageUrl,System.currentTimeMillis()+6L*60L*60L*1000L).apply();cachedOk=true;backgroundLog("image-url-cache-hit","file="+priorName+" url="+imageUrl);runOnUiThread(()->{if(webView!=null){String cached=getCachedSiteThumbnail(pageUrl);webView.evaluateJavascript("window.__siteThumbCached("+JSONObject.quote(pageUrl)+","+JSONObject.quote(cached)+");window.__bgImageCached&&window.__bgImageCached("+JSONObject.quote(imageUrl)+","+JSONObject.quote(pageUrl)+",true);",null);}});return;}}
     URL u=new URL(imageUrl);if(!"https".equalsIgnoreCase(u.getProtocol())&&!"http".equalsIgnoreCase(u.getProtocol()))return;
     c=(HttpURLConnection)u.openConnection();c.setConnectTimeout(9000);c.setReadTimeout(12000);c.setInstanceFollowRedirects(true);
     c.setRequestProperty("User-Agent","Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131 Mobile Safari/537.36");c.setRequestProperty("Accept","image/avif,image/webp,image/apng,image/*,*/*;q=0.8");c.setRequestProperty("Accept-Language","zh-CN,zh;q=0.9,en;q=0.8");if(pageUrl!=null&&pageUrl.startsWith("http")){c.setRequestProperty("Referer",pageUrl);String cookie=CookieManager.getInstance().getCookie(imageUrl);if(cookie!=null&&!cookie.isEmpty())c.setRequestProperty("Cookie",cookie);}
     int status=c.getResponseCode();String type=(c.getContentType()==null?"":c.getContentType().split(";")[0]).toLowerCase();
     if(status<200||status>=300){backgroundLog("image-http-error","status="+status+" type="+type+" url="+imageUrl);return;}
     InputStream in=c.getInputStream();java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();byte[] buf=new byte[8192];int n;
     while((n=in.read(buf))!=-1){if(bytes.size()+n>20*1024*1024){in.close();return;}bytes.write(buf,0,n);}in.close();byte[] data=bytes.toByteArray();if(data.length==0)return;
     String ext=type.contains("png")?".png":type.contains("webp")?".webp":type.contains("gif")?".gif":type.contains("avif")?".avif":type.contains("jpeg")||type.contains("jpg")?".jpg":".jpg";
     if(data.length<16){backgroundLog("image-invalid","too-small url="+imageUrl+" type="+type);return;}BitmapFactory.Options bounds=new BitmapFactory.Options();bounds.inJustDecodeBounds=true;BitmapFactory.decodeByteArray(data,0,data.length,bounds);if(bounds.outWidth<1||bounds.outHeight<1){backgroundLog("image-invalid-dimensions","size="+bounds.outWidth+"x"+bounds.outHeight+" type="+type+" bytes="+data.length+" url="+imageUrl);return;}if(type.isEmpty()||!type.startsWith("image/"))backgroundLog("image-mime-mismatch","type="+type+" decoded="+bounds.outWidth+"x"+bounds.outHeight+" url="+imageUrl);if(bounds.outWidth>=bounds.outHeight)backgroundLog("ai-landscape-candidate","size="+bounds.outWidth+"x"+bounds.outHeight+" url="+imageUrl+" action=continue-to-person-recognition");
     PersonRecognitionResult ai=recognizePerson(data);backgroundLog("ai-result","person="+ai.personDetected+" personScore="+ai.personScore+" face="+ai.faceDetected+" faceScore="+ai.faceScore+" body="+ai.bodyDetected+" bodyScore="+ai.bodyScore+" url="+imageUrl);if(!ai.personDetected){backgroundLog("ai-reject-retryable","reason=no-face-or-body-evidence url="+imageUrl);saveRejectedRecognitionImage(data,ext);return;}
     byte[] digest=MessageDigest.getInstance("SHA-256").digest(data);StringBuilder hash=new StringBuilder();for(byte b:digest)hash.append(String.format("%02x",b));
     File dir=backgroundCacheDir();if(!dir.exists()&&!dir.mkdirs())return;
     String key=hash.toString();File[] existing=dir.listFiles();String cachedName=key+ext;
     if(existing!=null)for(File f:existing)if(f.getName().startsWith(key+".")){cachedName=f.getName();break;}
     File out=new File(dir,cachedName);if(!out.exists())try(FileOutputStream stream=new FileOutputStream(out)){stream.write(data);}
     cachedOk=true;getSharedPreferences("crawler_state",MODE_PRIVATE).edit().putLong("next:"+pageUrl,System.currentTimeMillis()+6L*60L*60L*1000L).apply();backgroundLog("image-cache-success","file="+cachedName+" bytes="+data.length+" page="+pageUrl);getSharedPreferences("image_cache_index",MODE_PRIVATE).edit().putString(pageUrl,cachedName).putString("image:"+imageUrl,cachedName).apply();runOnUiThread(()->{if(webView!=null){String cached=getCachedSiteThumbnail(pageUrl);webView.evaluateJavascript("window.__siteThumbCached("+JSONObject.quote(pageUrl)+","+JSONObject.quote(cached)+");window.__bgImageCached&&window.__bgImageCached("+JSONObject.quote(imageUrl)+","+JSONObject.quote(pageUrl)+",true);",null);}});
    }catch(Exception e){backgroundLog("image-download-error","url="+imageUrl+" error="+e.getClass().getSimpleName()+":"+e.getMessage());}finally{if(c!=null)c.disconnect();activeImageDownloads.remove(imageUrl);if(!cachedOk)runOnUiThread(()->{if(webView!=null)webView.evaluateJavascript("window.__bgImageCached&&window.__bgImageCached("+JSONObject.quote(imageUrl)+","+JSONObject.quote(pageUrl)+",false);",null);});}});
   }
@JavascriptInterface public void cachePreviewImages(String pageUrl,String json){
    if(pageUrl==null||(!pageUrl.startsWith("https://")&&!pageUrl.startsWith("http://"))||json==null)return;
    try{
     JSONArray urls=new JSONArray(json);int accepted=0;
     for(int i=0;i<urls.length()&&accepted<120;i++){
      String imageUrl=urls.optString(i,"");if(!imageUrl.startsWith("https://")&&!imageUrl.startsWith("http://"))continue;
      String key=pageUrl+"\n"+imageUrl;if(!previewCapturedCandidates.add(key))continue;
      if(previewCapturedCandidates.size()>4000){previewCapturedCandidates.clear();previewCapturedCandidates.add(key);}
      cacheBackgroundImage(imageUrl,pageUrl);accepted++;
     }
     if(accepted>0)backgroundLog("preview-page-candidates","page="+pageUrl+" accepted="+accepted);
    }catch(Exception e){backgroundLog("preview-capture-parse-error","page="+pageUrl+" error="+e.getClass().getSimpleName());}
   }
   @JavascriptInterface public void rejectBackgroundImage(String imageUrl,String pageUrl){
    if(imageUrl==null||imageUrl.trim().isEmpty())return;
    android.content.SharedPreferences prefs=getSharedPreferences("image_cache_index",MODE_PRIVATE);
    prefs.edit().putString("rejected:"+imageUrl,"rejected").apply();
    backgroundExecutor.execute(()->{try{
     String mapped=prefs.getString("image:"+imageUrl,null);if(mapped==null)return;
     File source=new File(backgroundCacheDir(),mapped);if(!source.isFile())return;
     File dir=new File(backgroundCacheDir(),"未通过识别");if(!dir.exists()&&!dir.mkdirs())return;
     File target=new File(dir,mapped);
     if(!source.renameTo(target)){try(InputStream in=new java.io.FileInputStream(source);FileOutputStream out=new FileOutputStream(target)){byte[] b=new byte[8192];int n;while((n=in.read(b))!=-1)out.write(b,0,n);}source.delete();}
     android.content.SharedPreferences.Editor e=prefs.edit();
     for(java.util.Map.Entry<String,?> entry:prefs.getAll().entrySet())if(mapped.equals(String.valueOf(entry.getValue())))e.remove(entry.getKey());
     e.putString("rejected:"+imageUrl,"rejected").apply();
     backgroundLog("manual-image-rejected","url="+imageUrl+" file="+mapped+" page="+pageUrl);
    }catch(Exception ex){backgroundLog("manual-image-reject-error","url="+imageUrl+" error="+ex.getClass().getSimpleName());}});
   }
   @JavascriptInterface public String getCachedBackgroundImages(){
    // 按图片缓存目录实际内容读取：不限制图片数量、总容量或单张图片大小。
    long started=System.currentTimeMillis();
    try{
     File base=getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES);if(base==null)base=getFilesDir();File dir=new File(base,"图片缓存");
     File[] files=dir.listFiles();if(files==null)return "[]";
     java.util.Arrays.sort(files,(x,y)->Long.compare(y.lastModified(),x.lastModified()));
     android.content.SharedPreferences prefs=getSharedPreferences("image_cache_index",MODE_PRIVATE);
     JSONArray out=new JSONArray();int count=0;long totalBytes=0;
     for(File file:files){
      if(!file.isFile())continue;
      String name=file.getName().toLowerCase();
      if(!(name.endsWith(".jpg")||name.endsWith(".jpeg")||name.endsWith(".png")||name.endsWith(".webp")||name.endsWith(".gif")||name.endsWith(".avif")))continue;
      String mime=name.endsWith(".png")?"image/png":name.endsWith(".webp")?"image/webp":name.endsWith(".gif")?"image/gif":name.endsWith(".avif")?"image/avif":"image/jpeg";
      String siteUrl="asian-photo-cache",imageUrl="";for(java.util.Map.Entry<String,?> entry:prefs.getAll().entrySet())if(file.getName().equals(String.valueOf(entry.getValue()))){String k=entry.getKey();if(k.startsWith("image:"))imageUrl=k.substring(6);else if(!k.startsWith("rejected:"))siteUrl=k;}if(!imageUrl.isEmpty()&&"rejected".equals(prefs.getString("rejected:"+imageUrl,null)))continue;
      try(InputStream in=new java.io.FileInputStream(file)){
       java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();byte[] buf=new byte[8192];int n;
       while((n=in.read(buf))!=-1)bytes.write(buf,0,n);
       byte[] cachedData=bytes.toByteArray();if(cachedData.length==0)continue;
       BitmapFactory.Options cachedBounds=new BitmapFactory.Options();cachedBounds.inJustDecodeBounds=true;BitmapFactory.decodeByteArray(cachedData,0,cachedData.length,cachedBounds);
       if(cachedBounds.outWidth<1||cachedBounds.outHeight<1){backgroundLog("startup-cache-undecodable","file="+file.getName());continue;}
       JSONObject item=new JSONObject();item.put("source","data:"+mime+";base64,"+Base64.encodeToString(cachedData,Base64.NO_WRAP));item.put("siteUrl",siteUrl);if(!imageUrl.isEmpty())item.put("imageUrl",imageUrl);out.put(item);
       count++;totalBytes+=cachedData.length;
      }catch(Exception readError){backgroundLog("startup-cache-read-error","file="+file.getName()+" error="+readError.getClass().getSimpleName());}
     }
     backgroundLog("startup-cache-loaded","count="+count+" bytes="+totalBytes+" elapsedMs="+(System.currentTimeMillis()-started));
     return out.toString();
    }catch(Exception e){backgroundLog("startup-cache-error",e.getClass().getSimpleName()+":"+e.getMessage());return "[]";}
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
     try(InputStream in=c.getInputStream()){java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();byte[] buf=new byte[8192];int n;while((n=in.read(buf))!=-1){if(bytes.size()+n>20*1024*1024)return;bytes.write(buf,0,n);}byte[] digest=MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray());StringBuilder hash=new StringBuilder();for(byte b:digest)hash.append(String.format("%02x",b));File[] cached=dir.listFiles();if(cached!=null)for(File f:cached)if(f.getName().startsWith(hash.toString()+"."))f.delete();}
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
   @JavascriptInterface public void requestImageCandidates(String url,String id){fetchImages(url,id);}
   @JavascriptInterface public void importLocalBackgroundImages(){runOnUiThread(()->MainActivity.this.importLocalBackgroundImages());}
  },"AndroidBridge");
  webView.setWebChromeClient(new WebChromeClient(){
   @Override public boolean onShowFileChooser(WebView v,android.webkit.ValueCallback<Uri[]> cb,FileChooserParams p){if(fileChooserCallback!=null)fileChooserCallback.onReceiveValue(null);fileChooserCallback=cb;Intent i=new Intent(Intent.ACTION_GET_CONTENT);i.addCategory(Intent.CATEGORY_OPENABLE);i.setType("*/*");i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);startActivityForResult(Intent.createChooser(i,"选择要保存的文件"),2025);return true;}
   @Override public boolean onCreateWindow(WebView v,boolean dialog,boolean gesture,android.os.Message msg){WebView popup=new WebView(MainActivity.this);popup.setWebViewClient(new WebViewClient(){@Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest r){openExternal(r.getUrl());return true;}@Override public void onPageStarted(WebView v,String url,android.graphics.Bitmap icon){if(url!=null&&(url.startsWith("http://")||url.startsWith("https://")))openExternal(Uri.parse(url));}});WebView.WebViewTransport t=(WebView.WebViewTransport)msg.obj;t.setWebView(popup);msg.sendToTarget();return true;}
  });
  if(state==null)webView.loadUrl("file:///android_asset/page.html");else webView.restoreState(state);
 }

 private String importedImageExtension(String mime){
  if(mime==null)return ".jpg";String m=mime.toLowerCase();
  if(m.contains("png"))return ".png";if(m.contains("webp"))return ".webp";
  if(m.contains("gif"))return ".gif";if(m.contains("avif"))return ".avif";
  if(m.contains("jpeg")||m.contains("jpg"))return ".jpg";return null;
 }
 private boolean importOneBackgroundImage(Uri uri)throws Exception{
  if(uri==null)return false;
  String mime=getContentResolver().getType(uri);String ext=importedImageExtension(mime);
  if(ext==null)return false;
  byte[] data;
  try(InputStream in=getContentResolver().openInputStream(uri)){
   if(in==null)return false;java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();
   byte[] buffer=new byte[8192];int n;
   while((n=in.read(buffer))!=-1){if(bytes.size()+n>20*1024*1024)return false;bytes.write(buffer,0,n);}
   data=bytes.toByteArray();
  }
  if(data.length<16)return false;
  BitmapFactory.Options bounds=new BitmapFactory.Options();bounds.inJustDecodeBounds=true;
  BitmapFactory.decodeByteArray(data,0,data.length,bounds);
  if(bounds.outWidth<1||bounds.outHeight<1)return false;
  if(bounds.outWidth>=bounds.outHeight){saveRejectedRecognitionImage(data,ext);return false;}
  byte[] digest=MessageDigest.getInstance("SHA-256").digest(data);StringBuilder hash=new StringBuilder();
  for(byte b:digest)hash.append(String.format("%02x",b));
  File dir=backgroundCacheDir();if(!dir.exists()&&!dir.mkdirs())return false;
  File out=new File(dir,hash.toString()+ext);if(out.exists())return false;
  try(FileOutputStream stream=new FileOutputStream(out)){stream.write(data);stream.getFD().sync();}
  return true;
 }
 private void importLocalBackgroundImages(){
  try{
   Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT);intent.addCategory(Intent.CATEGORY_OPENABLE);
   intent.setType("image/*");intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);
   startActivityForResult(intent,2027);
  }catch(Exception e){android.widget.Toast.makeText(this,"无法打开图片选择器",android.widget.Toast.LENGTH_SHORT).show();}
 }
 @Override protected void onActivityResult(int requestCode,int resultCode,Intent data){
  super.onActivityResult(requestCode,resultCode,data);
  if(requestCode==2025&&fileChooserCallback!=null){Uri[] results=null;if(resultCode==RESULT_OK&&data!=null){if(data.getClipData()!=null){int n=data.getClipData().getItemCount();results=new Uri[n];for(int i=0;i<n;i++)results[i]=data.getClipData().getItemAt(i).getUri();}else if(data.getData()!=null)results=new Uri[]{data.getData()};}fileChooserCallback.onReceiveValue(results);fileChooserCallback=null;}
  else if(requestCode==2027){
   int imported=0,duplicates=0,failed=0;
   if(resultCode==RESULT_OK&&data!=null){
    ArrayList<Uri> selected=new ArrayList<>();
    if(data.getClipData()!=null){for(int i=0;i<data.getClipData().getItemCount();i++)selected.add(data.getClipData().getItemAt(i).getUri());}
    else if(data.getData()!=null)selected.add(data.getData());
    for(Uri uri:selected){try{if(importOneBackgroundImage(uri))imported++;else duplicates++;}catch(Exception e){failed++;backgroundLog("local-image-import-error","error="+e.getClass().getSimpleName()+":"+e.getMessage());}}
   }
   if(imported>0&&webView!=null)webView.evaluateJavascript("window.__refreshCachedBackgrounds&&window.__refreshCachedBackgrounds();",null);
   String message="导入完成："+imported+" 张";if(duplicates>0)message+="，重复或不支持 "+duplicates+" 张";if(failed>0)message+="，失败 "+failed+" 张";
   android.widget.Toast.makeText(this,resultCode==RESULT_OK?message:"已取消导入",android.widget.Toast.LENGTH_LONG).show();
  }
  else if(requestCode==2026){if(resultCode==RESULT_OK&&data!=null&&data.getData()!=null&&pendingDownloadBytes!=null){try(OutputStream out=getContentResolver().openOutputStream(data.getData())){if(out!=null)out.write(pendingDownloadBytes);android.widget.Toast.makeText(this,"文件已保存",android.widget.Toast.LENGTH_SHORT).show();}catch(Exception e){android.widget.Toast.makeText(this,"保存失败",android.widget.Toast.LENGTH_SHORT).show();}}pendingDownloadBytes=null;}
 }
 private void openExternal(Uri uri){try{startActivity(new Intent(Intent.ACTION_VIEW,uri));}catch(Exception ignored){}}
 @Override public void onBackPressed(){if(previewContainer!=null&&previewContainer.getVisibility()==View.VISIBLE){if(previewWebView!=null&&previewWebView.canGoBack())previewWebView.goBack();else closeAndroidPreview();}else if(webView!=null&&webView.canGoBack())webView.goBack();else super.onBackPressed();}
 @Override protected void onSaveInstanceState(Bundle out){if(webView!=null)webView.saveState(out);super.onSaveInstanceState(out);}
 @Override protected void onDestroy(){backgroundExecutor.shutdownNow();crawlerExecutor.shutdownNow();if(crawlerWebView!=null){crawlerWebView.stopLoading();crawlerWebView.destroy();crawlerWebView=null;}if(previewWebView!=null){previewWebView.stopLoading();previewWebView.destroy();previewWebView=null;}super.onDestroy();}
}
