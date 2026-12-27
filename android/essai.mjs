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
  const q0=Date.now();const r=await Promise.race([new Promise(r=>wait.set(i,r)),nap(45000).then(()=>{throw Error("pas de réponse : "+e.slice(0,60))})]);
  if(Date.now()-q0>10000)console.log("LENT",Date.now()-q0,"ms :",e.slice(0,60));
  if(r.result?.exceptionDetails)throw Error(r.result.exceptionDetails.exception?.description||"erreur");
  return r.result?.result?.value;
}
// Sur une branche de travail, la page de la branche remplace celle qui est en ligne, le temps de l'essai.
const LOCAL=!!process.env.PAGE_LOCALE;
function serve(q){
  const f=q.request.url.includes("version.json")?"version.json":"index.html";
  ws.send(JSON.stringify({id:++id,method:"Fetch.fulfillRequest",params:{requestId:q.requestId,responseCode:200,responseHeaders:[{name:"Content-Type",value:f==="index.html"?"text/html; charset=utf-8":"application/json"}],body:readFileSync(f).toString("base64")}}));
}
async function local(){
  const i=++id;ws.send(JSON.stringify({id:i,method:"Fetch.enable",params:{patterns:[{urlPattern:"*/Clint/?*",resourceType:"Document"},{urlPattern:"*/Clint/version.json*"}]}}));await new Promise(r=>wait.set(i,r));
  await js("location.reload()").catch(()=>{});await nap(4000);
}
async function link(){
  let seen="";
  for(let n=0;n<40;n++){
    try{
      const pid=sh("pidof",P).trim();adb("forward","tcp:9333",`localabstract:webview_devtools_remote_${pid}`);
      const all=await (await fetch("http://127.0.0.1:9333/json")).json();seen=all.map(t=>t.url.slice(0,80)).join(" ; ")||"aucune page";const t=all.find(t=>t.url.includes("/Clint/"));
      if(t){
        ws=new WebSocket(t.webSocketDebuggerUrl);await new Promise((r,j)=>{ws.onopen=r;ws.onerror=j});
        ws.onmessage=m=>{const d=JSON.parse(m.data);if(d.method==="Fetch.requestPaused")return serve(d.params);wait.get(d.id)?.(d);wait.delete(d.id)};return;
      }
    }catch(e){seen=String(e.message).slice(0,200)}
    await nap(1500);
  }
  throw Error("page introuvable, vu : "+seen);
}
const until=async(e,t=20000)=>{for(const f=Date.now()+t;Date.now()<f;await nap(500))if(await js(e))return true;return false};
const FAKE=`window.T={r:null,a:0,v:0,last:"",txt:[]};window.WebSocket=class{
 static OPEN=1;constructor(){this.readyState=1;setTimeout(()=>this.onopen?.({}),50)}
 send(m){const j=JSON.parse(m),r=j.realtimeInput||{};if(j.setup){if(j.setup.tools?.[0].googleSearch){this.readyState=3;setTimeout(()=>this.onclose?.({code:1008,reason:"quota"}),50);return}T.ws=this;this.say({setupComplete:{}})}if(r.audio)T.a++;if(j.toolResponse)T.r=j.toolResponse.functionResponses[0].response;if(r.video){T.v++;T.last=r.video.data}
  if(r.text){T.txt.push(r.text);this.say({serverContent:{outputTranscription:{text:"Je te suis."},turnComplete:true}})}}
 say(o){setTimeout(()=>this.onmessage?.({data:JSON.stringify(o)}),50)}close(){this.readyState=3}addEventListener(k,f){this["on"+k]=f}};1`;
// La page ne passe en mode bulle qu'une fois la fenêtre flottante acceptée par Android.
const bubble=()=>js("document.documentElement.classList.contains('bulle')&&innerWidth<=120&&!document.hidden");
// Même comparaison que l'appli pour décider si l'écran a changé.
const moved=a=>js(`(async()=>{const t=async d=>{const i=new Image();i.src="data:image/jpeg;base64,"+d;await i.decode();const c=document.createElement("canvas");c.width=64;c.height=36;const x=c.getContext("2d",{willReadFrequently:true});x.drawImage(i,0,0,64,36);return thumb({kind:"app",shot:i,tx:x})};return changed(await t("${a}"),await t(T.last))})()`);
// Le lanceur du simulateur se bloque parfois et sa fenêtre d'alerte recouvre la bulle : on le ferme. Un blocage de Clint, lui, reste un échec.
async function calm(){
  for(let i=0;i<4;i++){
    const m=/Application Not Responding: ([\w.]+)/.exec(sh("dumpsys","window","windows"));if(!m)return;
    if(m[1]===P)return ok("Clint ne se bloque pas",false,"alerte Android");
    console.log("simulateur : alerte fermée,",m[1]);sh("am","force-stop",m[1]);await nap(1500);
  }
}
// Centre réel de la bulle, qui a pu être déplacée.
function where(){
  const w=sh("dumpsys","window","windows").split(/\n\s*Window #/).find(x=>x.includes(P)&&x.includes("APPLICATION_OVERLAY")),f=/[ \t]frame=\[(\d+),(\d+)\]\[(\d+),(\d+)\]/.exec(w||"");
  if(!f)throw Error("bulle introuvable : "+(w||"aucune fenêtre").slice(0,300));
  return [Math.round((+f[1]+ +f[3])/2)+"",Math.round((+f[2]+ +f[4])/2)+""];
}
try{
  for(const p of ["RECORD_AUDIO","POST_NOTIFICATIONS","CAMERA","READ_CALENDAR"])sh("pm","grant",P,"android.permission."+p);
  sh("appops","set",P,"SYSTEM_ALERT_WINDOW","allow");sh("appops","set",P,"PROJECT_MEDIA","allow");
  sh("settings","put","global","hide_error_dialogs","1"); // plantages du simulateur lui-même
  await calm();
  sh("am","start","-W","-n",P+"/.MainActivity");await link();if(LOCAL)await local();
  ok("page chargée",await until("document.readyState==='complete'&&location.href.includes('/Clint/')&&!!window.ClintApp",60000),await js("navigator.userAgent"));
  await js("localStorage.cp_key='X';localStorage.cp_attn='tout';1");await js("location.reload()").catch(()=>{});await nap(4000);await js(FAKE);
  ok("bouton Me suivre",/Me suivre/.test(await js("document.getElementById('goScr').innerText")));shot("1-accueil");
  ok("version essayée",await js("VERSION")===JSON.parse(readFileSync("version.json")).version,"version "+await js("VERSION"));
  await js("document.querySelector('#proj .main').click();$('pNom').value='Terrasse';$('pEtape').value='Devis';$('pAction').value='Appeler';$('pForm').requestSubmit();1");
  ok("projet sur l'accueil, Discuter visible",await js("/Terrasse[^]*Devis[^]*Appeler/.test($('proj').innerText)&&(r=>r.top>0&&r.bottom<=innerHeight)($('goTalk').getBoundingClientRect())"));await nap(800);shot("14-projet");
  const ex=await js("memDownload('clint-memoire')"),fx=sh("ls","/sdcard/Download").split("\n").map(l=>l.trim()).filter(l=>l.startsWith("clint-memoire"));
  ok("export enregistré en .json, sans clé",fx.length===1&&fx[0]===ex&&(t=>t.projets[0].nom==="Terrasse"&&!JSON.stringify(t).includes("cp_key"))(JSON.parse(sh("cat","/sdcard/Download/"+fx[0]))),fx.join());
  await js("document.getElementById('ok').checked=true;document.getElementById('goScr').click()");
  ok("session démarrée",await until("T.v>0"),await js("document.getElementById('err')?.innerText||''"));
  const b0=Date.now();let seen=false;while(!seen&&Date.now()-b0<12000){seen=await bubble();if(!seen)await nap(200)}ok("première bulle affichée",seen,`après ${Date.now()-b0} ms, simulateur compris`);await nap(1500);
  sh("am","start","-a","android.intent.action.DIAL");await nap(5000);shot("2-bulle");
  const a=await js("({a:T.a,v:T.v,h:document.hidden,w:innerWidth})");await nap(6000);const b=await js("({a:T.a,v:T.v,l:T.last})");
  ok("micro actif par-dessus une autre appli",b.a-a.a>60,`${b.a-a.a} paquets en 6 s`);
  ok("écran suivi",b.v-a.v>=4,`${b.v-a.v} images en 6 s`);ok("page jamais masquée",!a.h,"largeur "+a.w);
  writeFileSync(`${out}/3-vu-par-clint.jpg`,Buffer.from(b.l,"base64"));
  await nap(1500);const mv=await moved(b.l);ok("image stable malgré l'animation",!mv);if(mv)console.log("DIFF",await js(`(async()=>{const t=async d=>{const i=new Image();i.src="data:image/jpeg;base64,"+d;await i.decode();const c=document.createElement("canvas");c.width=64;c.height=36;const x=c.getContext("2d");x.drawImage(i,0,0,64,36);return thumb({kind:"app",shot:i,tx:x})};const a=await t("${b.l}"),z=await t(T.last),o=[];for(let i=128;i<z.length;i++)if(Math.abs(a[i]-z[i])>10)o.push((i%64)+","+(i>>6)+":"+Math.round(a[i])+">"+Math.round(z[i]));return o.length+" "+o.slice(0,30).join(" ")})()`));if(mv)writeFileSync(`${out}/3b-instable.jpg`,Buffer.from(await js("T.last"),"base64"));
  // Appui de presque une seconde : il doit ouvrir le panneau comme un appui bref
  await calm();const c0=where(),p0=Date.now();sh("input","swipe",...c0,...c0,"900");
  ok("panneau ouvert",await until("innerWidth>=300&&document.documentElement.classList.contains('ouverte')",10000),`après ${Date.now()-p0} ms ; `+await js("innerWidth+' '+document.documentElement.className"));await nap(600);shot("4-panneau");
  sh("input","swipe","540","1400","540","700","400");await nap(1500);shot("5-deplace");
  sh("am","start","-a","android.settings.SETTINGS");await nap(4000);ok("changement d'écran reçu",await moved(b.l));
  sh("settings","put","system","accelerometer_rotation","0");sh("settings","put","system","user_rotation","1");
  const r0=Date.now(),wide=await until("new Promise(r=>{const i=new Image();i.onload=()=>r(i.width>i.height);i.src='data:image/jpeg;base64,'+T.last})",15000);
  ok("suit la rotation",wide,`après ${Date.now()-r0} ms ; `+sh("dumpsys","display").split("\n").filter(l=>/mCurrentOrientation|mOverrideDisplayInfo.*Clint/.test(l)).join(" ").slice(0,300));await nap(1000);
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
  // Seuil large : le simulateur calcule l'animation sans carte graphique. Le défaut corrigé (attente de onStop) prenait 4 à 7 s à lui seul, en plus de ce délai.
  const tl=adb("logcat","-d","-v","epoch","-s","Clint").split("\n"),at=x=>+tl.filter(l=>l.includes(x)).at(-1)?.trim().split(/\s+/)[0],own=Math.round((at("bulle prête")-at("départ de Clint"))*1000);
  ok("bulle rapide",own>=0&&own<4000,`après ${own} ms dans l'appli`);
  const m=await js("T.a");await nap(3000);ok("micro en discussion",await js("T.a")-m>30);shot("6-discussion");
  // Pause automatique, bulle à l'écran : micro rendu au téléphone, puis rallumé en touchant la bulle
  const notif=()=>sh("dumpsys","notification","--noredact");
  // Son en bulle : Android 17 peut rendre muette une appli jugée en arrière-plan
  await js("S.busy=true;(()=>{const n=48000,b=new Int16Array(n);for(let i=0;i<n;i++)b[i]=9000*Math.sin(i/20);play(S,b64(b.buffer))})();1");await nap(1200);
  const au=sh("dumpsys","audio"),uid=(/(?:userId|appId)=(\d+)/.exec(sh("dumpsys","package",P))||[])[1],pl=au.split("\n").filter(l=>l.includes("AudioPlaybackConfiguration")&&l.includes(uid+"/"));
  const hard=au.split("\n").filter(l=>/harden|AppOps|playback.*(denied|muted|block)/i.test(l)&&(l.includes(uid)||l.includes(P)||/harden/i.test(l))).slice(-12);
  ok("son en bulle non coupé",pl.some(l=>/state:started/.test(l)&&!/muted(State|):?\s*(?!none|\[?\]?|0)\w*(op|hard|playback)/i.test(l))&&!hard.some(l=>/(muted|denied|block).*fr\.clint|fr\.clint.*(muted|denied|block)/i.test(l)),"");
  console.log("SON uid",uid,"\nSON "+pl.join("\nSON ")+"\nSON "+hard.join("\nSON "));
  await until("!speaking(S)",8000);
  await js("S.at=1;1");ok("pause automatique",await until("S.paused&&T.ws.readyState===3"),await js("JSON.stringify([S.paused,S.ready,S.busy])"));
  const z=await js("T.a");await nap(3000);ok("aucun son envoyé en pause",await js("T.a")===z&&await js("S.streams.length===0"));ok("notification de pause",/Clint en pause, micro coupé/.test(notif()));shot("12-pause");
  await calm();sh("input","tap",...where());ok("la bulle rallume le micro",await until(`!S.paused&&S.ready&&T.a>${z}+20`,15000),await js("JSON.stringify([S?.paused,S?.ready,T.a])"));ok("notification à jour",/Clint t'écoute/.test(notif()));
  await js("unfold();1");await nap(800);
  // Bouton d'alimentation : Clint choisi comme assistant
  sh("cmd","role","add-role-holder","--user","0","android.app.role.ASSISTANT",P);ok("accepté comme assistant",sh("cmd","role","get-role-holders","--user","0","android.app.role.ASSISTANT").includes(P));
  await js("S.at=1;1");await until("S.paused");sh("input","keyevent","KEYCODE_ASSIST");ok("geste : réveil sans quitter l'appli",await until("!S.paused&&S.ready",15000)&&await js("document.documentElement.classList.contains('bulle')"));
  await js("end();1");await nap(1500);sh("input","keyevent","KEYCODE_HOME");await nap(1500);sh("input","keyevent","KEYCODE_ASSIST");ok("geste : lance la discussion",await until("!!S&&S.ready&&S.kind==='talk'",20000),await js("document.getElementById('err').innerText"));
  await js("end();1");await nap(1500);sh("input","keyevent","KEYCODE_HOME");await nap(1500);sh("cmd","statusbar","add-tile",P+"/.Tuile");await nap(2500);sh("cmd","statusbar","click-tile",P+"/.Tuile");ok("tuile : lance la discussion",await until("!!S&&S.ready",20000));
  sh("cmd","statusbar","collapse");sh("input","keyevent","KEYCODE_HOME");await nap(3000);ok("bulle après la tuile",await bubble());
  // Outils du téléphone
  const tool=async(name,args)=>{await js("T.r=null;1");await js(`T.ws.say({toolCall:{functionCalls:[{id:"x",name:${JSON.stringify(name)},args:${JSON.stringify(args)}}]}})`);await until("!!T.r");return js("T.r")};
  const w=await tool("meteo",{ville:"Valenciennes"});ok("météo réelle",w.jours?.length===5&&typeof w.maintenant?.temperature_2m==="number",JSON.stringify(w).slice(0,200));
  const k=await tool("chercher_web",{question:"fibre optique FTTH"});ok("secours Wikipédia réel, clé refusée",/Wikipédia seulement/.test(k.origine)&&k.resultat.length>100,JSON.stringify(k).slice(0,260));
  const ph=await tool("chercher_lieu",{quoi:"pharmacie",ville:"Valenciennes"});ok("lieux réels",ph.lieux?.length>=5&&ph.lieux.some(x=>x.horaires!=="non renseignés"),JSON.stringify(ph).slice(0,900));await js("document.getElementById('actNo').click()");
  for(const t of ["une","politique","tech","nord"]){const d=JSON.parse(await js(`direct("${t}").then(l=>JSON.stringify(l.map(x=>[x.source,x.date,x.titre])))`));const src=[...new Set(d.map(x=>x[0]))];ok("infos en direct réelles : "+t,src.length>=2,src.join(", ")+" | "+JSON.stringify(d[0]||""))}
  const top=()=>(sh("dumpsys","activity","activities").match(/(?:topResumedActivity|ResumedActivity)[:=].*/)||[""])[0];
  const yes=()=>js("document.getElementById('vYes').click()"),home=async()=>{sh("am","start","-n",P+"/.MainActivity");await nap(2500)};
  await tool("creer_tableau",{nom:"Essai",lignes:[{cellules:["Titre","Nombre"]},{cellules:["A","12,5"]}]});await nap(500);
  ok("fiche tient dans la bulle",await js("[...document.querySelectorAll('#act a,#stop,#mic')].every(e=>{const r=e.getBoundingClientRect();return r.height>0&&r.top>=0&&r.bottom<=innerHeight})"));ok("fiche signalée dans la bulle",await js("!document.getElementById('act').hidden&&!document.getElementById('val').open"));shot("8-fiche-bulle");
  await js("document.querySelector('#act a').click()");await nap(3500);ok("fiche ouverte en grand",await js("document.getElementById('val').open&&!document.documentElement.classList.contains('bulle')"));shot("9-fiche");
  ok("rien avant validation",!/Essai/.test(sh("ls","/sdcard/Download")));await yes();await nap(3000);
  const f=sh("ls","-l","/sdcard/Download");ok("fichier enregistré",/Essai - .*\.xlsx/.test(f),f.trim().split("\n").at(-1));
  await home();const ag=await js("ClintApp.agenda(Date.now(),Date.now()+864e5)");ok("agenda lisible",ag==="[]",ag);
  ok("agenda fermé par défaut",/désactivée/.test((await tool("lire_agenda",{du:"2026-12-27"})).erreur));
  const list=JSON.parse(await js("ClintApp.apps()"));ok("applis listées",list.length>5,list.map(x=>x.nom).join(", "));
  await tool("proposer_appli",{nom:"Settings"});await yes();await nap(3000);ok("ouvre une appli",/settings/i.test(top()),top());await home();
  await tool("proposer_a_claude",{texte:"Bonjour"});await yes();await nap(800);ok("Claude absent expliqué",/pas été trouvée/.test(await js("document.getElementById('vErr').innerText")));await js("document.getElementById('vNo').click()");
  await tool("proposer_rendez_vous",{titre:"Chantier",debut:"2027-01-04T10:00"});await yes();await nap(3500);const ev=await js("document.getElementById('vErr').hidden?'ouvert':document.getElementById('vErr').innerText");ok("agenda : ouvert ou absence expliquée",/ouvert|Aucune appli/.test(ev),ev+" "+top());shot("10-agenda");await home();await js("CARD&&document.getElementById('vNo').click()");
  await tool("proposer_email",{objet:"Réunion & café",corps:"Bonjour,\nà demain"});await yes();await nap(3500);const em=await js("document.getElementById('vErr').hidden?'ouvert':document.getElementById('vErr').innerText");ok("mail : ouvert ou absence expliquée",/ouvert|Aucune messagerie/.test(em),em+" "+top());await home();
  // Dossier confié : choisi dans le vrai sélecteur d'Android, puis ouverture par le nom
  sh("mkdir","-p","/sdcard/Documents/Clint/Sous");adb("push","Test_Clint.xlsx","/sdcard/Documents/Clint/Suivi_chantiers 2026.xlsx");adb("push","Test_Clint.xlsx","/sdcard/Documents/Clint/Sous/Planning equipe.xlsx");sh("content","call","--uri","content://media","--method","scan_volume","--arg","external_primary");
  const texte=async(re,t=15000)=>{for(const f=Date.now()+t;Date.now()<f;await nap(700)){let x="";try{sh("uiautomator","dump","/sdcard/ui.xml");x=sh("cat","/sdcard/ui.xml")}catch{}
    const m=[...x.matchAll(/<node [^>]*>/g)].map(m=>m[0]).find(n=>re.test((/ text="([^"]*)"/.exec(n)||[])[1]||"")&&/bounds=/.test(n));
    if(m){const b=/bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"/.exec(m);sh("input","tap",""+((+b[1]+ +b[3])>>1),""+((+b[2]+ +b[4])>>1));return true}}return false};
  ok("sans dossier : expliqué",/Mes tableaux/.test((await tool("ouvrir_tableau",{nom:"suivi chantiers"})).erreur));
  await js("ClintApp.docFolder();1");await nap(3000);const e1=await texte(/^Clint$/),e2=await texte(/^use this folder$/i),e3=await texte(/^allow$/i);await nap(2500);
  ok("dossier choisi",e1&&e2&&e3&&JSON.parse(await js("ClintApp.docState()")).dossier==="Clint",JSON.stringify([e1,e2,e3])+await js("ClintApp.docState()"));shot("13-dossier");
  await home();await tool("modifier_projet",{etape:"Travaux"});ok("projet modifié depuis la bulle : attend l'accord",await js("projNow().etape==='Devis'&&!!CARD"));await js("ClintApp.open();1");await nap(3000);await js("document.getElementById('val').open||document.querySelector('#act a').click();1");await nap(1500);await yes();await nap(800);ok("projet modifié après accord",await js("projNow().etape==='Travaux'&&projNow().action==='Appeler'"));
  await home();const d1=await tool("ouvrir_tableau",{nom:"suivi chantier"});ok("ouvert par son nom, depuis la bulle",d1.ouvert&&d1.nom==="Suivi_chantiers 2026.xlsx"&&/3 erreurs/.test(d1.consignes),JSON.stringify(d1).slice(0,300));
  ok("sous-dossier",(await tool("ouvrir_tableau",{nom:"planning équipe"})).ouvert);ok("nom inconnu : rien d'ouvert",(await tool("ouvrir_tableau",{nom:"budget vacances"})).ouvert===false);
  await js("ClintApp.docResult(1);ClintApp.docOpen(9001,99);1");await nap(800);ok("rien hors de la liste",/inconnu/.test(await js("ClintApp.docResult(9001)")));await js("ClintApp.open();1");await nap(3000);
  // Partager > Clint, avec le fichier que l'appli a elle-même enregistré plus haut
  const id=(/_id=(\d+), _display_name=Essai/.exec(sh("content","query","--uri","content://media/external/downloads","--projection","_id:_display_name"))||[])[1];
  const partage=async a=>{sh("am","start","-a","android.intent.action."+a,"-t","application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",...(a==="SEND"?["--eu","android.intent.extra.STREAM"]:["-d"]),"content://media/external/downloads/"+id,"-n",P+"/.MainActivity");await nap(3500)};
  await partage("SEND");ok("partage reçu en discussion",await js("document.getElementById('fdlg').open&&/^Essai/.test(document.getElementById('fName').innerText)&&!!S"),await js("document.getElementById('fName').innerText+document.getElementById('err').innerText"));shot("11-partage");
  await js("document.getElementById('fYes').click()");await nap(800);ok("tableau donné sans couper",/Appelle lire_tableau/.test(await js("T.txt.at(-1)"))&&await js("!!S&&FILE.cells===4"));
  await js("FILE=null");await partage("VIEW");ok("ouvrir avec Clint",await js("document.getElementById('fdlg').open"));await js("document.getElementById('fNo').click()");
  ok("Clint proposé pour les tableaux",/fr\.clint/.test(sh("cmd","package","query-activities","--brief","-a","android.intent.action.SEND","-t","application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")));
  await tool("demander_tableau",{});await yes();await nap(3500);ok("choix du fichier",/documentsui|picker/i.test(top()),top());
  // Le sélecteur rouvre sur le dernier dossier : Retour remonte d'abord les dossiers, puis ferme.
  let back=0;while(/documentsui|picker/i.test(top())&&back<6){sh("input","keyevent","KEYCODE_BACK");back++;await nap(1200)}await nap(1800);
  ok("retour du choix, session gardée",await js("!!S&&!document.documentElement.classList.contains('bulle')"),`après ${back} retours ; ${await js("[!!S,document.documentElement.className].join()")} ; ${top()}`);
  ok("Clint toujours là",await until("T.ws.readyState===1&&!!window.S||T.a>0"));
  // Captures réduites dans le journal, lisibles sans télécharger d'archive.
  for(const n of ["1-accueil","2-bulle","4-panneau","5-deplace","7-session","6-discussion","12-pause","13-dossier","14-projet","8-fiche-bulle","9-fiche"]){
    const d=readFileSync(`${out}/${n}.png`).toString("base64");
    const j=await js(`new Promise(r=>{const i=new Image();i.onload=()=>{const c=document.createElement("canvas");c.width=400;c.height=400*i.height/i.width;c.getContext("2d").drawImage(i,0,0,c.width,c.height);r(c.toDataURL("image/jpeg",.6).split(",")[1])};i.src="data:image/png;base64,${d}"})`);
    console.log(`IMG ${n} ${j}`);
  }
  console.log("IMG 3-vu-par-clint "+readFileSync(`${out}/3-vu-par-clint.jpg`).toString("base64"));
  // Partage alors que Clint est fermé
  sh("am","force-stop",P);await nap(1000);await partage("SEND");await link();ok("dossier gardé après redémarrage",JSON.parse(await js("ClintApp.docState()")).ok);ok("partage reçu à froid",await until("window.APP!==0&&document.getElementById('fdlg')?.open",30000));
}catch(e){ok("déroulé",false,e.stack);try{shot("erreur")}catch{}}
const log=adb("logcat","-d");ok("aucun plantage",!/FATAL EXCEPTION[\s\S]{0,300}fr\.clint/.test(log));
const journal=log.split("\n").filter(l=>/ Clint |AndroidRuntime|fr\.clint/i.test(l)).slice(-250);if(bad)console.log(journal.slice(-80).join("\n"));
writeFileSync(`${out}/journal.txt`,lines.join("\n")+"\n\n"+journal.join("\n"));
process.exit(bad?1:0);
