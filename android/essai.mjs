// Essai de bout en bout sur un Android simulé : la vraie page, le vrai micro et la vraie capture ; seul Google est remplacé.
import {execFileSync as x} from "node:child_process";
import {readFileSync,writeFileSync,mkdirSync} from "node:fs";
const P="fr.clint.app",out="resultats";mkdirSync(out,{recursive:true});
const adb=(...a)=>x("adb",a,{encoding:"utf8",maxBuffer:5e7}),sh=(...a)=>adb("shell",...a),nap=t=>new Promise(r=>setTimeout(r,t));
const shot=n=>writeFileSync(`${out}/${n}.png`,x("adb",["exec-out","screencap","-p"],{maxBuffer:5e7}));
let bad=0;const lines=[],ok=(n,c,d="")=>{if(!c)bad++;const l=`${c?"PASS":"FAIL"} ${n} ${d}`;lines.push(l);console.log(l)};
let ws,id=0;const wait=new Map();
async function js(e){
  const i=++id;ws.send(JSON.stringify({id:i,method:"Runtime.evaluate",params:{expression:e,awaitPromise:true,returnByValue:true,userGesture:true}}));
  const r=await Promise.race([new Promise(r=>wait.set(i,r)),nap(15000).then(()=>{throw Error("pas de réponse : "+e.slice(0,60))})]);
  if(r.result?.exceptionDetails)throw Error(r.result.exceptionDetails.exception?.description||"erreur");
  return r.result?.result?.value;
}
async function link(){
  let seen="";
  for(let n=0;n<40;n++){
    try{
      const pid=sh("pidof",P).trim();adb("forward","tcp:9333",`localabstract:webview_devtools_remote_${pid}`);
      const all=await (await fetch("http://127.0.0.1:9333/json")).json();seen=all.map(t=>t.url.slice(0,80)).join(" ; ")||"aucune page";const t=all.find(t=>t.url.includes("/Clint/"));
      if(t){
        ws=new WebSocket(t.webSocketDebuggerUrl);await new Promise((r,j)=>{ws.onopen=r;ws.onerror=j});
        ws.onmessage=m=>{const d=JSON.parse(m.data);wait.get(d.id)?.(d);wait.delete(d.id)};return;
      }
    }catch(e){seen=String(e.message).slice(0,200)}
    await nap(1500);
  }
  throw Error("page introuvable, vu : "+seen);
}
const until=async(e,t=20000)=>{for(const f=Date.now()+t;Date.now()<f;await nap(500))if(await js(e))return true;return false};
const FAKE=`window.T={a:0,v:0,last:"",txt:[]};window.WebSocket=class{
 static OPEN=1;constructor(){this.readyState=1;setTimeout(()=>this.onopen?.({}),50)}
 send(m){const j=JSON.parse(m),r=j.realtimeInput||{};if(j.setup)this.say({setupComplete:{}});if(r.audio)T.a++;if(r.video){T.v++;T.last=r.video.data}
  if(r.text){T.txt.push(r.text);this.say({serverContent:{outputTranscription:{text:"Je te suis."},turnComplete:true}})}}
 say(o){setTimeout(()=>this.onmessage?.({data:JSON.stringify(o)}),50)}close(){this.readyState=3}addEventListener(k,f){this["on"+k]=f}};1`;
// La page ne passe en mode bulle qu'une fois la fenêtre flottante acceptée par Android.
const bubble=()=>js("document.documentElement.classList.contains('bulle')&&innerWidth<=120&&!document.hidden");
// Même comparaison que l'appli pour décider si l'écran a changé.
const moved=a=>js(`(async()=>{const t=async d=>{const i=new Image();i.src="data:image/jpeg;base64,"+d;await i.decode();const c=document.createElement("canvas");c.width=64;c.height=36;const x=c.getContext("2d",{willReadFrequently:true});x.drawImage(i,0,0,64,36);return thumb({kind:"app",shot:i,tx:x})};return changed(await t("${a}"),await t(T.last))})()`);
try{
  for(const p of ["RECORD_AUDIO","POST_NOTIFICATIONS","CAMERA"])sh("pm","grant",P,"android.permission."+p);
  sh("appops","set",P,"SYSTEM_ALERT_WINDOW","allow");sh("appops","set",P,"PROJECT_MEDIA","allow");
  sh("am","start","-W","-n",P+"/.MainActivity");await link();
  ok("page chargée",await until("document.readyState==='complete'&&location.href.includes('/Clint/')&&!!window.ClintApp",60000),await js("navigator.userAgent"));
  await js("localStorage.cp_key='X';1");await js("location.reload()").catch(()=>{});await nap(4000);await js(FAKE);
  ok("bouton Me suivre",/Me suivre/.test(await js("document.getElementById('goScr').innerText")));shot("1-accueil");
  await js("document.getElementById('ok').checked=true;document.getElementById('goScr').click()");
  ok("session démarrée",await until("T.v>0"),await js("document.getElementById('err')?.innerText||''"));await nap(3000);
  ok("bulle affichée",await bubble());
  sh("am","start","-a","android.intent.action.DIAL");await nap(5000);shot("2-bulle");
  const a=await js("({a:T.a,v:T.v,h:document.hidden,w:innerWidth})");await nap(6000);const b=await js("({a:T.a,v:T.v,l:T.last})");
  ok("micro actif par-dessus une autre appli",b.a-a.a>60,`${b.a-a.a} paquets en 6 s`);
  ok("écran suivi",b.v-a.v>=4,`${b.v-a.v} images en 6 s`);ok("page jamais masquée",!a.h,"largeur "+a.w);
  writeFileSync(`${out}/3-vu-par-clint.jpg`,Buffer.from(b.l,"base64"));
  await nap(1500);ok("image stable malgré l'animation",!await moved(b.l));
  sh("input","tap","921","1481");await nap(2000);
  ok("panneau ouvert",await js("innerWidth>=300&&document.documentElement.classList.contains('ouverte')"));shot("4-panneau");
  sh("input","swipe","540","1400","540","700","400");await nap(1500);shot("5-deplace");
  sh("am","start","-a","android.settings.SETTINGS");await nap(4000);ok("changement d'écran reçu",await moved(b.l));
  sh("settings","put","system","accelerometer_rotation","0");sh("settings","put","system","user_rotation","1");await nap(4000);
  ok("suit la rotation",await js("new Promise(r=>{const i=new Image();i.onload=()=>r(i.width>i.height);i.src='data:image/jpeg;base64,'+T.last})"));
  sh("settings","put","system","user_rotation","0");await nap(3000);
  await js("document.getElementById('back').click()");await nap(3500);
  ok("retour dans l'appli",!await bubble()&&!await js("document.documentElement.classList.contains('bulle')"));shot("7-session");
  const n=await js("T.a");await nap(2000);ok("conversation intacte",await js("T.a")>n);
  await js("document.getElementById('stop').click()");await nap(2500);
  ok("tout s'arrête",!/ServiceRecord.*ClintService/.test(sh("dumpsys","activity","services",P))&&!await bubble());
  await js("document.getElementById('goTalk').click()");ok("discussion seule",await until("document.getElementById('live').offsetParent!==null||getComputedStyle(document.getElementById('live')).display!=='none'"));await nap(1500);
  sh("input","keyevent","KEYCODE_HOME");const h0=Date.now();let up=false;while(!up&&Date.now()-h0<10000){up=await bubble();if(!up)await nap(200)}
  const late=Date.now()-h0;ok("bulle en discussion",up,`après ${late} ms, simulateur compris`);
  // Part de l'appli seule : du signal de départ d'Android jusqu'à la bulle prête.
  // Seuil large : le simulateur calcule l'animation sans carte graphique. Le défaut corrigé (attente de onStop) prenait 4 à 7 s.
  const tl=adb("logcat","-d","-v","epoch","-s","Clint").split("\n"),at=x=>+tl.filter(l=>l.includes(x)).at(-1)?.trim().split(/\s+/)[0],own=Math.round((at("bulle prête")-at("départ de Clint"))*1000);
  ok("bulle rapide",own>=0&&own<3000,`après ${own} ms dans l'appli`);
  const m=await js("T.a");await nap(3000);ok("micro en discussion",await js("T.a")-m>30);shot("6-discussion");
  // Captures réduites dans le journal, lisibles sans télécharger d'archive.
  for(const n of ["1-accueil","2-bulle","4-panneau","5-deplace","7-session","6-discussion"]){
    const d=readFileSync(`${out}/${n}.png`).toString("base64");
    const j=await js(`new Promise(r=>{const i=new Image();i.onload=()=>{const c=document.createElement("canvas");c.width=400;c.height=400*i.height/i.width;c.getContext("2d").drawImage(i,0,0,c.width,c.height);r(c.toDataURL("image/jpeg",.6).split(",")[1])};i.src="data:image/png;base64,${d}"})`);
    console.log(`IMG ${n} ${j}`);
  }
  console.log("IMG 3-vu-par-clint "+readFileSync(`${out}/3-vu-par-clint.jpg`).toString("base64"));
}catch(e){ok("déroulé",false,e.stack);try{shot("erreur")}catch{}}
const log=adb("logcat","-d");ok("aucun plantage",!/FATAL EXCEPTION[\s\S]{0,300}fr\.clint/.test(log));
const journal=log.split("\n").filter(l=>/ Clint |AndroidRuntime|fr\.clint/i.test(l)).slice(-250);if(bad)console.log(journal.slice(-80).join("\n"));
writeFileSync(`${out}/journal.txt`,lines.join("\n")+"\n\n"+journal.join("\n"));
process.exit(bad?1:0);
