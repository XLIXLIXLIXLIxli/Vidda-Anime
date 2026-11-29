package ru.vida.anime;

import android.app.*;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import org.json.JSONObject;

public class MainActivity extends Activity {
    private WebView web;
    private FrameLayout root;
    private View custom;
    private WebChromeClient.CustomViewCallback customCallback;
    private SharedPreferences prefs, test;
    private int episode;
    private boolean advancing;
    private Features f;
    private final java.util.Set<String> seenHosts = java.util.Collections.synchronizedSet(new java.util.HashSet<>());
    private final Handler handler = new Handler(Looper.getMainLooper());
    private static final String HOST = "kodikplayer.com";
    private static final String ORIGIN = "https://kodikplayer.com";
    private static final int SAVE_INTERVAL_MS = 5000;
    /** Серия считается просмотренной, когда до конца осталось меньше этого (титры + превью). */
    private static final int WATCHED_TAIL_SEC = 120;

    /** Функции, которые можно выключить в меню → «Настройки». */
    static final class Features {
        static final String[] KEYS = {"ui_hide","q720","skip","remote","osd","osd_fix","adblock","adblock_fast","progress","log","wvdebug"};
        static final String[] TITLES = {
            "Скрыть интерфейс Kodik (CSS)",
            "Автовыбор 720p",
            "Автопропуск опенинга",
            "Пульт через приложение (иначе — кнопки идут в плеер Kodik)",
            "Плашка со временем поверх видео",
            "  ↳ исправление: убирать плашку полностью, когда скрыта",
            "Блокировка рекламы (перехват всех запросов)",
            "  ↳ исправление: видео-запросы пропускать без проверки",
            "Сохранение позиции и автопереход к следующей серии",
            "Подробный лог запросов",
            "Отладка WebView (DevTools)",
        };
        static final boolean[] DEFAULTS = {true,true,true,true,true,false,true,false,true,false,false};
        final boolean[] on = new boolean[KEYS.length];
        boolean get(String k) { for (int i = 0; i < KEYS.length; i++) if (KEYS[i].equals(k)) return on[i]; return false; }
        static Features load(SharedPreferences p) {
            Features f = new Features();
            for (int i = 0; i < KEYS.length; i++) f.on[i] = p.getBoolean(KEYS[i], DEFAULTS[i]);
            return f;
        }
        void save(SharedPreferences p) {
            SharedPreferences.Editor e = p.edit();
            for (int i = 0; i < KEYS.length; i++) e.putBoolean(KEYS[i], on[i]);
            e.apply();
        }
        String summary() {
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < KEYS.length; i++) if (on[i]) b.append(b.length() > 0 ? "," : "").append(KEYS[i]);
            return b.length() == 0 ? "всё выключено" : b.toString();
        }
    }

    // Скрипт внутри iframe Kodik (только https://kodikplayer.com). %CFG% — включённые функции.
    private static final String PLAYER_SCRIPT = """
        (function(){
          var C=%CFG%;
          if(C.ui_hide){
            var install=function(){
              var st=document.createElement('style');
              /* Родной интерфейс Kodik скрыт целиком: управление и индикация — наша плашка в оболочке.
                 Остаются только субтитры (.fp-captions), индикатор загрузки и сообщения об ошибках. */
              st.textContent='.fp-ui>*:not(.fp-waiting):not(.fp-x-waiting):not(.fp-message),'
                +'.fp-help,.fp-context-menu,.fp-skip-button,.movie-panel{display:none!important}'
                +'.flowplayer,.fp-player,.fp-ui{cursor:none!important}';
              document.head.appendChild(st);
            };
            if(document.head)install();else document.addEventListener('DOMContentLoaded',install,{once:true});
          }

          if(C.q720){
            var tries=0,clicked=false;
            var q720=setInterval(function(){
              if(++tries>120){console.log('VIDA_QUALITY: timeout');clearInterval(q720);return;}
              var q=document.querySelector('.fp-quality-dropdown div[data-quality="720"]');if(!q)return;
              if(q.classList.contains('blocked')){console.log('VIDA_QUALITY: blocked');clearInterval(q720);return;}
              if(q.classList.contains('current')){console.log('VIDA_QUALITY: selected 720');clearInterval(q720);return;}
              if(!clicked){q.click();clicked=true;}
            },500);
          }

          var cancelResume=function(){};
          function restorePosition(seconds, source){
            cancelResume();
            var video, timeout, target=seconds;
            function cleanup(){
              clearTimeout(timeout);
              document.removeEventListener('loadedmetadata', onMetadata, true);
              if(video)video.removeEventListener('seeked', finish);
              cancelResume=function(){};
            }
            function finish(){
              cleanup();
              var actual=video?video.currentTime:null;
              source.postMessage({key:'vida_resume_done',seconds:actual,
                restored:actual!==null&&Math.abs(actual-target)<2},'https://vida.invalid');
            }
            function restore(){
              document.removeEventListener('loadedmetadata', onMetadata, true);
              video.pause();
              target=Number.isFinite(video.duration)?Math.min(seconds,Math.max(0,video.duration-1)):seconds;
              if(Math.abs(video.currentTime-target)<2){finish();return;}
              video.addEventListener('seeked', finish, {once:true});
              try{video.currentTime=target;}catch(err){finish();}
            }
            function onMetadata(event){
              if(!event.target.matches?.('video.fp-engine'))return;
              video=event.target;
              restore();
            }
            cancelResume=cleanup;
            timeout=setTimeout(finish, 10000);
            video=document.querySelector('video.fp-engine');
            if(video&&video.readyState>=HTMLMediaElement.HAVE_METADATA)restore();
            else document.addEventListener('loadedmetadata', onMetadata, true);
          }

          // Команды от оболочки vida.invalid: запуск, пульт и статистика кадров.
          window.addEventListener('message',function(e){
            if(e.origin!=='https://vida.invalid'||!e.data||e.data.key!=='vida_cmd')return;
            var c=e.data.cmd;
            if(c==='resume'&&Number.isFinite(e.data.seconds)){
              restorePosition(e.data.seconds,e.source);
              return;
            }
            if(c==='seek')cancelResume();
            if(c==='stats'){
              var v=document.querySelector('video.fp-engine');if(!v||!v.getVideoPlaybackQuality)return;
              var q=v.getVideoPlaybackQuality();
              e.source.postMessage({key:'vida_stats',dropped:q.droppedVideoFrames,total:q.totalVideoFrames,h:v.videoHeight},'https://vida.invalid');
              return;
            }
            if(c==='skipinfo'){
              // Интервалы кнопки «Пропустить» из настроек плеера: [{start,end,title}], один раз за серию.
              var sb=window.player&&window.player.settings&&window.player.settings.skipButton;
              e.source.postMessage({key:'vida_skip',list:sb?JSON.parse(JSON.stringify(sb)):[]},'https://vida.invalid');
              return;
            }
            var p=window.player,a=p&&p.flowApi;if(!a)return;
            try{
              if(c==='play'){if(a.paused)a.resume();}
              else if(c==='pause'){if(!a.paused)a.pause();}
              else if(c==='toggle'){if(a.paused)a.resume();else a.pause();}
              else if(c==='seek'&&typeof e.data.seconds==='number'){a.seek(e.data.seconds);}
            }catch(err){console.log('VIDA_CMD error '+err);}
          });

        })();
        """;

    // Локальная страница-оболочка: iframe Kodik + своя плашка (OSD). %OSD% — разметка плашки или пусто.
    private static final String SHELL_HTML = """
        <!doctype html><html><head><meta name='viewport' content='width=device-width,initial-scale=1'><style>
        html,body{margin:0;width:100%;height:100%;background:#000;overflow:hidden;font-family:sans-serif}
        iframe{border:0;width:100%;height:100%}
        #osd{position:fixed;left:4%;right:4%;top:5%;padding:14px 22px;border-radius:14px;background:rgba(10,12,18,.78);
          color:#fff;pointer-events:none;opacity:0;transition:opacity .25s;display:flex;align-items:center;gap:18px}
        #osd.on{opacity:1}
        #ico{font-size:30px;width:34px;text-align:center}
        #txt{font-size:20px;white-space:nowrap;min-width:150px}
        #ep{font-size:16px;color:#bbb;white-space:nowrap}
        #bar{flex:1;height:6px;background:rgba(255,255,255,.25);border-radius:3px;overflow:hidden}
        #fill{height:100%;width:0;background:#F2B544}
        </style></head><body>
        <iframe src='%SRC%' allowfullscreen allow='autoplay; fullscreen; encrypted-media; picture-in-picture'></iframe>
        %OSD%
        <script>
        (function(){
          var f=document.querySelector('iframe'),O='https://kodikplayer.com',FIX=%OSDFIX%;
          var S={t:0,dur:0,playing:false,started:false,ended:false,stats:null},startAt=%START%,resumed=false,
              restoring=startAt>5,resumeFailed=false,autoplay,hideT,seekTarget=null,seekT;
          var o=document.getElementById('osd');
          if(o&&FIX)o.style.display='none';
          /* Автопропуск опенинга без опроса страницы: интервал опенинга берём у плеера один раз,
             а время и так приходит раз в секунду (kodik_player_time_update). Одна перемотка за серию. */
          var SKIP=%SKIP%,op=null,skipKnown=!SKIP,skipAsks=0,skipDone=false;
          function checkSkip(t){
            if(!SKIP||skipDone)return;
            if(!skipKnown){ if(t>0&&t%3===0&&skipAsks<10){skipAsks++;cmd('skipinfo');} return; }
            if(op&&t>=op.start&&t<op.end-2){skipDone=true;cmd('seek',{seconds:op.end});S.t=op.end;console.log('VIDA_SKIP: '+op.start+' -> '+op.end);}
            else if(op&&t>=op.end)skipDone=true;
          }
          function api(m,extra){var v={method:m};for(var k in extra)v[k]=extra[k];f.contentWindow.postMessage({key:'kodik_player_api',value:v},O);}
          function cmd(c,extra){var v={key:'vida_cmd',cmd:c};for(var k in extra)v[k]=extra[k];f.contentWindow.postMessage(v,O);}
          function fmt(s){s=Math.max(0,Math.floor(s));var h=Math.floor(s/3600),m=Math.floor(s%3600/60),x=s%60;return (h?h+':'+(m<10?'0':''):'')+m+':'+(x<10?'0':'')+x;}
          function visible(){return o&&(!FIX||o.style.display!=='none');}
          function draw(){
            if(!visible())return;
            var t=seekTarget!=null?seekTarget:S.t;
            document.getElementById('ico').textContent=S.playing?'▶':'❚❚';
            document.getElementById('txt').textContent=fmt(t)+' / '+(S.dur?fmt(S.dur):'--:--');
            document.getElementById('fill').style.width=(S.dur?Math.min(100,t/S.dur*100):0)+'%';
          }
          function show(ms){
            if(!o)return;
            if(FIX)o.style.display='flex';
            draw();o.classList.add('on');clearTimeout(hideT);
            if(S.playing)hideT=setTimeout(function(){o.classList.remove('on');if(FIX)o.style.display='none';},ms||3000);
          }
          function stopAutoplay(){clearInterval(autoplay);}
          function startAutoplay(){
            stopAutoplay();
            api('play');
            var attempts=0;
            autoplay=setInterval(function(){
              if(++attempts>=30){stopAutoplay();return;}
              api('play');
            },1000);
          }
          function resume(){
            if(resumed)return;resumed=true;
            if(restoring)cmd('resume',{seconds:startAt});
          }
          window.addEventListener('message',function(e){
            if(e.source!==f.contentWindow||e.origin!==O||!e.data)return;
            var k=e.data.key,v=e.data.value;
            if(k==='vida_stats'){S.stats={dropped:e.data.dropped,total:e.data.total,h:e.data.h};}
            else if(k==='vida_resume_done'){
              if(!restoring)return;
              restoring=false;
              resumeFailed=!e.data.restored;
              if(Number.isFinite(e.data.seconds))S.t=e.data.seconds;
              draw();
              startAutoplay();
            }
            else if(k==='vida_skip'){
              var list=e.data.list||[];
              for(var i=0;i<list.length;i++){var it=list[i];if(/опенинг|opening/i.test((it.title||'')+' '+(it.chapterTitle||''))){op={start:+it.start,end:+it.end};break;}}
              if(list.length||skipAsks>=10){skipKnown=true;console.log('VIDA_SKIP: opening '+(op?op.start+'-'+op.end:'not found'));}
            }
            else if(k==='kodik_player_video_started'){S.started=true;stopAutoplay();if(SKIP&&!skipKnown){skipAsks++;cmd('skipinfo');}}
            else if(k==='kodik_player_play'){S.playing=true;S.ended=false;stopAutoplay();show();}
            else if(k==='kodik_player_pause'){S.playing=false;show();}
            else if(k==='kodik_player_time_update'&&typeof v==='number'){
              if(restoring){if(S.started&&v>=1)resume();return;}
              S.t=v;if(seekTarget==null)draw();checkSkip(v);
            }
            else if(k==='kodik_player_duration_update'&&typeof v==='number'){S.dur=v;draw();}
            else if(k==='kodik_player_video_ended'){S.ended=true;S.playing=false;show();}
          });
          f.addEventListener('load',startAutoplay);
          window.vida={
            toggle:function(){if(!S.started){api('play');return;}cmd('toggle');},
            play:function(){if(!S.started)api('play');else cmd('play');},
            pause:function(){cmd('pause');},
            seek:function(d){
              var base=seekTarget!=null?seekTarget:restoring?startAt:S.t;
              if(restoring)startAutoplay();
              restoring=false;
              resumeFailed=false;
              seekTarget=Math.max(0,S.dur?Math.min(S.dur-2,base+d):base+d);show();
              clearTimeout(seekT);seekT=setTimeout(function(){cmd('seek',{seconds:seekTarget});S.t=seekTarget;seekTarget=null;show();},450);
            },
            osd:function(){show(4000);},
            stats:function(){cmd('stats');},
            state:function(){return JSON.stringify({ep:%EP%,t:S.t,dur:S.dur,ended:S.ended,playing:S.playing,started:S.started,restoring:restoring||resumeFailed,stats:S.stats});}
          };
        })();
        </script></body></html>
        """;

    private static final String OSD_HTML =
        "<div id='osd'><div id='ico'>▶</div><div id='txt'>0:00 / 0:00</div><div id='bar'><div id='fill'></div></div><div id='ep'>Серия %EP%</div></div>";

    private final Runnable saver = new Runnable() {
        @Override public void run() { saveProgress(); handler.postDelayed(this, SAVE_INTERVAL_MS); }
    };

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        prefs = getSharedPreferences("watch", MODE_PRIVATE);
        test = getSharedPreferences("test", MODE_PRIVATE);
        episode = prefs.getInt("episode", 524);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.rgb(15,18,26));
        setContentView(root);
        immersive();
        f = Features.load(test);
        startPlayer();
    }

    // ---------- Настройки ----------

    /** Выбор функций. Применяется перезапуском экрана; позиция в серии сохраняется. */
    private void showSettings() {
        recordStats(stats -> {
            boolean[] edit = f.on.clone();
            new AlertDialog.Builder(this)
                .setCustomTitle(titleView("Настройки функций"
                    + "\nКадры сейчас: " + (stats != null ? stats.replaceAll(" — .*", "") : "нет данных")))
                .setMultiChoiceItems(Features.TITLES, edit, (dlg, which, checked) -> edit[which] = checked)
                .setPositiveButton("Применить", (dlg, w) -> {
                    System.arraycopy(edit, 0, f.on, 0, edit.length); f.save(test); restartPlayer();
                })
                .setNeutralButton("По умолчанию", (dlg, w) -> {
                    System.arraycopy(Features.DEFAULTS, 0, f.on, 0, f.on.length); f.save(test); restartPlayer();
                })
                .setNegativeButton("Отмена", null)
                .show();
        });
    }

    /** Многострочный заголовок диалога (обычный обрезается на двух строках). */
    private TextView titleView(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(Color.WHITE);
        t.setTextSize(17);
        int p = (int) (20 * getResources().getDisplayMetrics().density);
        t.setPadding(p, p, p, p / 2);
        return t;
    }

    private void restartPlayer() {
        saveProgress();
        handler.postDelayed(this::recreate, 600);
    }

    private void startPlayer() {
        boolean debuggable = (getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0;
        WebView.setWebContentsDebuggingEnabled(debuggable && f.get("wvdebug"));
        web = new WebView(this);
        root.addView(web, new FrameLayout.LayoutParams(-1,-1));
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setSupportMultipleWindows(true);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web,true);
        if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) {
            String cfg = "{ui_hide:" + f.get("ui_hide") + ",q720:" + f.get("q720") + ",skip:" + f.get("skip") + "}";
            androidx.webkit.WebViewCompat.addDocumentStartJavaScript(web, PLAYER_SCRIPT.replace("%CFG%", cfg),
                java.util.Collections.singleton(ORIGIN));
            android.util.Log.i("VidaQuality", "Document-start injection supported; features: " + f.summary());
        } else {
            android.util.Log.w("VidaQuality", "Document-start injection unavailable");
            Toast.makeText(this,"Для автовыбора 720p и пропуска опенинга обновите Android System WebView",Toast.LENGTH_LONG).show();
        }
        // Без блокировки и лога shouldInterceptRequest не переопределяется вовсе — как в 0.7.
        boolean intercept = f.get("adblock") || f.get("log");
        web.setWebViewClient(intercept ? new InterceptingClient() : new BaseClient());
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onConsoleMessage(ConsoleMessage message) {
                String m = message.message();
                if(m.startsWith("VIDA_")) android.util.Log.i("VidaQuality", m);
                return true;
            }
            @Override public void onShowCustomView(View view, CustomViewCallback callback) {
                if(custom != null) { callback.onCustomViewHidden(); return; }
                custom = view; customCallback = callback;
                root.addView(view,new FrameLayout.LayoutParams(-1,-1));
                immersive();
            }
            @Override public void onHideCustomView() { hideVideo(); }
        });
        openEpisode(episode);
        web.requestFocus();
        scheduleSaver();
    }

    private class BaseClient extends WebViewClient {
        @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest r) {
            if (!r.isForMainFrame()) return false;
            Uri u = r.getUrl();
            if ("https".equals(u.getScheme()) && HOST.equals(u.getHost())) return false;
            Toast.makeText(MainActivity.this,"Внешняя ссылка не открыта",Toast.LENGTH_SHORT).show();
            return true;
        }
        @Override public void onPageFinished(WebView view, String url) {
            CookieManager.getInstance().flush();
        }
        @Override public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
            if(r.isForMainFrame()) Toast.makeText(MainActivity.this,"Не удалось загрузить сайт. Проверьте интернет/VPN: Меню → Обновить",Toast.LENGTH_LONG).show();
        }
    }

    private class InterceptingClient extends BaseClient {
        @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest r) {
            Uri u = r.getUrl();
            if (f.get("adblock_fast") && !f.get("log")) {
                String h = u.getHost();
                if (h != null && (h.endsWith("solodcdn.com") || h.endsWith(".kodikres.com"))) return null;
            }
            boolean block = f.get("adblock") && AdBlock.isAd(u);
            if (f.get("log")) {
                String p = u.getPath() == null ? "" : u.getPath();
                String key = u.getHost() + p.replaceAll("^(/[^/]*/?[^/]*).*", "$1");
                if (seenHosts.add(key)) android.util.Log.i("VidaAds", (block ? "BLOCK " : "allow ")
                    + (r.isForMainFrame() ? "[main] " : "") + u.getHost() + (p.length() > 80 ? p.substring(0, 80) : p));
            }
            return block ? AdBlock.empty() : null;
        }
    }

    // ---------- Пульт ----------

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        if (web == null) return super.dispatchKeyEvent(e);
        int code = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        boolean repeat = e.getRepeatCount() > 0;
        if (code == KeyEvent.KEYCODE_MENU) { if (down && !repeat) showMenu(); return true; }
        if (!f.get("remote")) return super.dispatchKeyEvent(e); // как в 0.7: клавиши уходят в WebView
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER: case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: case KeyEvent.KEYCODE_SPACE: case KeyEvent.KEYCODE_HEADSETHOOK:
                if (down && !repeat) js("vida.toggle()");
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY:
                if (down && !repeat) js("vida.play()");
                return true;
            case KeyEvent.KEYCODE_MEDIA_PAUSE: case KeyEvent.KEYCODE_MEDIA_STOP:
                if (down && !repeat) js("vida.pause()");
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT: case KeyEvent.KEYCODE_MEDIA_REWIND:
                if (down) js("vida.seek(" + (repeat ? -30 : -10) + ")");
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT: case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                if (down) js("vida.seek(" + (repeat ? 30 : 10) + ")");
                return true;
            case KeyEvent.KEYCODE_DPAD_UP: case KeyEvent.KEYCODE_INFO:
                if (down && !repeat) js("vida.osd()");
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (down && !repeat) showMenu();
                return true;
            case KeyEvent.KEYCODE_CHANNEL_UP: case KeyEvent.KEYCODE_MEDIA_NEXT: case KeyEvent.KEYCODE_PAGE_UP:
                if (down && !repeat) openEpisode(episode + 1);
                return true;
            case KeyEvent.KEYCODE_CHANNEL_DOWN: case KeyEvent.KEYCODE_MEDIA_PREVIOUS: case KeyEvent.KEYCODE_PAGE_DOWN:
                if (down && !repeat) openEpisode(Math.max(1, episode - 1));
                return true;
        }
        return super.dispatchKeyEvent(e);
    }

    private void js(String code) {
        if (web != null) web.evaluateJavascript("window.vida&&" + code, null);
    }

    // ---------- Статистика кадров ----------

    /** Запрашивает у плеера счётчик кадров и через ~0.5 с сохраняет его; callback получает строку. */
    private void recordStats(java.util.function.Consumer<String> callback) {
        if (web == null) { if (callback != null) callback.accept(null); return; }
        js("vida.stats()");
        handler.postDelayed(() -> {
            if (web == null) return;
            web.evaluateJavascript("window.vida?vida.state():null", value -> {
                String text = null;
                try {
                    JSONObject st = new JSONObject(new org.json.JSONTokener(value).nextValue().toString());
                    JSONObject q = st.optJSONObject("stats");
                    if (q != null && q.optInt("total", 0) > 0) {
                        int dr = q.optInt("dropped"), tot = q.optInt("total");
                        text = String.format(java.util.Locale.US, "пропущено %d из %d кадров (%.1f%%), %dp — %s",
                            dr, tot, dr * 100.0 / tot, q.optInt("h"), f.summary());
                        test.edit().putString("last_stats", text).apply();
                        android.util.Log.i("VidaStats", text);
                    }
                } catch (Exception ignored) { }
                if (callback != null) callback.accept(text);
            });
        }, 500);
    }

    // ---------- Прогресс просмотра ----------

    private void scheduleSaver() {
        handler.removeCallbacks(saver);
        if (web != null && f.get("progress")) handler.postDelayed(saver, SAVE_INTERVAL_MS);
    }

    private void saveProgress() {
        if (web == null || !f.get("progress")) return;
        final int ep = episode;
        web.evaluateJavascript("window.vida?vida.state():null", value -> {
            if (value == null || "null".equals(value) || ep != episode) return;
            try {
                JSONObject st = new JSONObject(new org.json.JSONTokener(value).nextValue().toString());
                double t = st.optDouble("t", 0), dur = st.optDouble("dur", 0);
                boolean ended = st.optBoolean("ended", false);
                // Пока грузится новая серия, может ответить ещё старая страница: принимаем только свою.
                if (st.optInt("ep", -1) != ep || !st.optBoolean("started", false)
                    || st.optBoolean("restoring", false)) return;
                SharedPreferences.Editor ed = prefs.edit();
                if (t > 0) ed.putInt("pos_" + ep, (int) t);
                if (dur > 0) ed.putInt("dur_" + ep, (int) dur);
                boolean watched = ended || (dur > 0 && t >= dur - WATCHED_TAIL_SEC);
                if (watched && !prefs.getBoolean("watched_" + ep, false)) {
                    ed.putBoolean("watched_" + ep, true);
                    if (ep > prefs.getInt("last_watched", 0)) ed.putInt("last_watched", ep);
                }
                ed.apply();
                if (ended && !advancing) {
                    advancing = true;
                    Toast.makeText(this, "Серия " + ep + " просмотрена. Дальше — серия " + (ep + 1), Toast.LENGTH_LONG).show();
                    handler.postDelayed(() -> { advancing = false; if (episode == ep) openEpisode(ep + 1); }, 3000);
                }
            } catch (Exception ignored) { }
        });
    }

    private int startPosition(int n) {
        int pos = prefs.getInt("pos_" + n, 0), dur = prefs.getInt("dur_" + n, 0);
        if (pos < 10) return 0;
        if (dur > 0 && pos >= dur - WATCHED_TAIL_SEC) return 0; // досмотрена — начинаем сначала
        return Math.max(0, pos - 3);
    }

    private static String fmt(int s) {
        int h = s / 3600, m = s % 3600 / 60, x = s % 60;
        return h > 0 ? String.format("%d:%02d:%02d", h, m, x) : String.format("%d:%02d", m, x);
    }

    private String episodeInfo(int n) {
        boolean watched = prefs.getBoolean("watched_" + n, false);
        int pos = prefs.getInt("pos_" + n, 0);
        if (watched) return "просмотрена ✓";
        if (pos >= 10) return "остановились на " + fmt(pos);
        return "не начата";
    }

    // ---------- UI ----------

    private void showMenu() {
        {
            int last = prefs.getInt("last_watched", 0);
            String[] items = {
                "Выбрать серию…",
                "Следующая серия (" + (episode + 1) + ")",
                "Предыдущая серия (" + Math.max(1, episode - 1) + ")",
                "Обновить",
                "Управление с пульта",
                "Настройки функций…",
                "Закрыть приложение",
            };
            new AlertDialog.Builder(this)
                .setCustomTitle(titleView("Серия " + episode + " — " + episodeInfo(episode)
                    + (last > 0 ? "\nПоследняя досмотренная: " + last : "")))
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0: chooseEpisode(); break;
                        case 1: openEpisode(episode + 1); break;
                        case 2: openEpisode(Math.max(1, episode - 1)); break;
                        case 3: openEpisode(episode); break;
                        case 4: showHelp(); break;
                        case 5: showSettings(); break;
                        case 6: finish(); break;
                    }
                })
                .setNegativeButton("Назад к просмотру", null)
                .show();
        }
    }
    private void showHelp() {
        new AlertDialog.Builder(this).setTitle("Управление с пульта")
            .setMessage("OK / Play-Pause — пауза и продолжение\n"
                + "◀ ▶ — перемотка на 10 секунд (удерживайте — по 30 секунд)\n"
                + "▲ — показать время\n"
                + "▼ или Меню — меню: выбор серии, настройки, выход\n"
                + "Канал +/− или ⏭ ⏮ — следующая/предыдущая серия\n"
                + "Назад — меню\n\n"
                + "Опенинг пропускается автоматически. Позиция в каждой серии запоминается, "
                + "при запуске просмотр продолжается с того же места. "
                + "После окончания серии включается следующая.\n\n"
                + "Любую из этих функций можно выключить: Меню → Настройки функций. "
                + "Если выключить «Пульт через приложение», меню открывается кнопкой Назад или Меню.")
            .setPositiveButton("Понятно", null).show();
    }
    private void immersive() {
        getWindow().getDecorView().setSystemUiVisibility(5894);
    }
    private void openEpisode(int n) {
        if (n != episode) saveProgress();
        episode = n;
        prefs.edit().putInt("episode",n).apply();
        int start = startPosition(n);
        Toast.makeText(this, "Серия " + n + (start > 0 ? " — продолжение с " + fmt(start) : ""), Toast.LENGTH_SHORT).show();
        String source = "https://kodikplayer.com/serial/33137/3d25fea41191255cfc695de55d4cd555/720p"
            + "?season=1&episode="+n+"&only_season=true&only_episode=true";
        String html = SHELL_HTML.replace("%OSD%", f.get("osd") ? OSD_HTML : "")
            .replace("%OSDFIX%", String.valueOf(f.get("osd_fix")))
            .replace("%SKIP%", String.valueOf(f.get("skip")))
            .replace("%SRC%", source.replace("&","&amp;"))
            .replace("%EP%", String.valueOf(n))
            .replace("%START%", String.valueOf(start));
        web.loadDataWithBaseURL("https://vida.invalid/",html,"text/html","UTF-8",null);
        web.requestFocus();
    }
    private void chooseEpisode() {
        EditText input = new EditText(this);
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        int last = prefs.getInt("last_watched", 0);
        int suggest = last > 0 && prefs.getBoolean("watched_" + episode, false) ? Math.max(episode, last) + 1 : episode;
        // Поле пустое, предложение — подсказкой: иначе цифры с пульта дописывались к старому номеру.
        input.setHint(String.valueOf(suggest));
        AlertDialog d = new AlertDialog.Builder(this).setTitle("Номер серии")
            .setMessage("Сейчас: серия " + episode + " — " + episodeInfo(episode)
                + (last > 0 ? "\nПоследняя досмотренная: " + last : ""))
            .setView(input)
            .setNegativeButton("Отмена",null).setPositiveButton("Открыть",null).create();
        d.setOnShowListener(v -> d.getButton(-1).setOnClickListener(w -> {
            String txt = input.getText().toString().trim();
            try { int n = txt.isEmpty() ? suggest : Integer.parseInt(txt);
                if(n<1 || n>10000) throw new NumberFormatException();
                openEpisode(n); d.dismiss();
            } catch(NumberFormatException e) { input.setError("Введите номер от 1 до 10000"); }
        })); d.show();
    }
    private void hideVideo() {
        if(custom != null) { root.removeView(custom); custom=null;
            WebChromeClient.CustomViewCallback cb=customCallback; customCallback=null; cb.onCustomViewHidden(); }
        immersive();
    }
    @Override public void onBackPressed() {
        if(custom != null) { hideVideo(); return; }
        if (web != null) { showMenu(); return; }
        super.onBackPressed();
    }
    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) { immersive(); if (web != null) web.requestFocus(); }
    }
    @Override protected void onPause() {
        saveProgress();
        if (!isFinishing()) recordStats(null);
        handler.removeCallbacks(saver);
        if (web != null) { web.onPause(); CookieManager.getInstance().flush(); }
        super.onPause();
    }
    @Override protected void onResume() {
        super.onResume();
        if(web!=null) web.onResume();
        scheduleSaver();
    }
    @Override protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (web != null) web.destroy();
        super.onDestroy();
    }
}
