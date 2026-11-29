with open('app/src/main/assets/tv.html', 'r', encoding='utf-8') as f:
    code = f.read()

# 1. Fix zapList()
old_zap_list = 'const zapList=()=>S.zap.length?S.zap:(S.favs.length?S.favs:S.channels);'
new_zap_list = 'const zapList=()=>(S.zap&&S.zap.length)?S.zap:((S.channels&&S.channels.length)?S.channels:(S.favs&&S.favs.length?S.favs:[]));'
if old_zap_list in code:
    code = code.replace(old_zap_list, new_zap_list, 1)

# 2. Replace play function with multi-attempt robust fallback
# We'll locate function play(ch,forceEngine,attempt=0)
idx1 = code.find('function play(ch')
if idx1 == -1:
    idx1 = code.find('function play(')

if idx1 != -1:
    # find where play ends (before function video.addEventListener or next function)
    idx2 = code.find("video.addEventListener('waiting'", idx1)
    if idx2 == -1:
        idx2 = code.find("function togglePlay()", idx1)
    
    if idx2 != -1:
        new_play_code = '''function play(ch,forceEngine,attempt=0){
  if(!ch||!ch.url)return;
  if(attempt===0){
    if(typeof rec !== 'undefined' && rec && rec.url!==ch.url)stopRecording();
    S.playing=ch;S.pending=-1;hideBanner();stats.total=0;
    const rEl = document.getElementById('stRes'); if(rEl) rEl.textContent='';
    const bEl = document.getElementById('stBw'); if(bEl) bEl.textContent='';
    updateNow();saveLast();
  }
  stopEngines();
  buffering=true;updSpin();
  let u = ch.url;
  if(attempt === 1 && cfg.proxy && !u.includes(cfg.proxy)){
    u = cfg.proxy.includes('{url}') ? cfg.proxy.replace('{url}', encodeURIComponent(ch.url)) : cfg.proxy + encodeURIComponent(ch.url);
  } else if(attempt >= 2){
    u = ch.url;
  }
  const eng = attempt >= 2 ? 'native' : (forceEngine || engineFor(u));
  try{
    if(eng==='hls'&&window.Hls&&Hls.isSupported()){
      let n=0;
      hls=new Hls({
        enableWorker:false,
        maxBufferLength:4,
        maxMaxBufferLength:8,
        liveSyncDurationCount:1,
        liveMaxLatencyDurationCount:2,
        maxBufferSize:16*1024*1024,
        manifestLoadingTimeOut:15000,
        manifestLoadingMaxRetry:3,
        fragLoadingTimeOut:15000,
        fragLoadingMaxRetry:3
      });
      hls.on(Hls.Events.MANIFEST_PARSED,applySubs);
      hls.on(Hls.Events.FRAG_LOADED,(_,d)=>{stats.total+=(d.frag&&d.frag.stats&&d.frag.stats.loaded)||0});
      hls.on(Hls.Events.ERROR,(_,d)=>{
        if(!d.fatal)return;
        if(d.type===Hls.ErrorTypes.NETWORK_ERROR&&n++<3){setTimeout(()=>{hls&&hls.startLoad()},1000)}
        else if(d.type===Hls.ErrorTypes.MEDIA_ERROR&&n++<3){hls&&hls.recoverMediaError()}
        else {
          if(attempt < 2){
            play(ch, forceEngine, attempt + 1);
          } else {
            playError();
          }
        }
      });
      hls.loadSource(u);hls.attachMedia(video);
    }else if(eng==='ts'&&window.mpegts&&mpegts.isSupported()){
      mpg=mpegts.createPlayer({type:'mpegts',isLive:true,url:u},{enableWorker:false,liveBufferLatencyChasing:true,lazyLoad:false});
      mpg.on(mpegts.Events.STATISTICS_INFO,i=>{mpgSpeed=i.speed||0});
      mpg.on(mpegts.Events.ERROR,()=>{
        if(attempt < 2){
          play(ch, forceEngine, attempt + 1);
        } else {
          playError();
        }
      });
      mpg.attachMediaElement(video);mpg.load();
    }else{
      video.src=u;
      video.load();
    }
  }catch(e){
    if(attempt < 2){
      play(ch, forceEngine, attempt + 1);
    } else {
      video.src=u;
      video.load();
    }
  }
  const p=video.play();
  if(p&&p.catch)p.catch(err=>{
    if(err&&err.name==='NotAllowedError'){
      video.muted=true;needUnmute=true;video.play().catch(()=>{});
      toast('Toca la pantalla o pulsa una tecla para activar el sonido',4500);
    } else if(attempt < 2){
      play(ch, forceEngine, attempt + 1);
    } else {
      playError();
    }
  });
}

'''
        code = code[:idx1] + new_play_code + code[idx2:]
        print('Successfully replaced play() function in tv.html')

with open('app/src/main/assets/tv.html', 'w', encoding='utf-8') as f:
    f.write(code)
print('tv.html updated successfully via script.')
