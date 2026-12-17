import "./landing.css";
import { LandingMotion } from "./LandingMotion";

/* Public marketing page for SushrutAI: the approved A2 "Midnight Orbit Story" concept, ported to React.
   Server-rendered markup; all motion lives in the client-only LandingMotion, which cleans up on unmount. */


/* Runs while the HTML is parsed, before the landing paints: landing choice > saved app theme > prefers-color-scheme. */
const THEME_BOOT = `(function(){try{var t=null;try{t=localStorage.getItem("sushrut.landing.theme")}catch(e){}` +
  `if(t!=="light"&&t!=="dark"){try{var p=JSON.parse(localStorage.getItem("sushrut.prefs")||"{}");` +
  `if(p.theme==="light")t="light";else if(p.theme==="dark"||p.theme==="dim")t="dark"}catch(e){}}` +
  `if(t!=="light"&&t!=="dark")t=matchMedia("(prefers-color-scheme: light)").matches?"light":"dark";` +
  `document.documentElement.setAttribute("data-lp-theme",t)}catch(e){document.documentElement.setAttribute("data-lp-theme","dark")}})();`;

export function Landing() {
  return (
    <div className="lp" id="lp-root">
      <script dangerouslySetInnerHTML={{ __html: THEME_BOOT }} />
      <a className="skip" href="#main">Skip to content</a>
      <div className="progress" aria-hidden="true"></div>
      <div className="sky" aria-hidden="true"><i className="a"></i><i className="b"></i><i className="c"></i><div className="stars" data-depth="0.06"></div></div>



      <header className="nav">
        <div className="wrap">
          <div className="nav-pill">
            <a className="brand" href="#top" aria-label="SushrutAI home"><img src="/brand/logo-mark.png" alt="" width="34" height="34" />SushrutAI</a>
            <nav className="nav-links" aria-label="Sections">
              <a href="#languages">Languages</a>
              <a href="#features">What it does</a>
              <a href="#how">How it works</a>
              <a href="#android">Android app</a>
            </nav>
<button type="button" className="theme-toggle" data-theme-toggle aria-label="Switch to light theme" title="Switch theme"><svg className="i-moon" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true"><path d="M21 12.8A9 9 0 1 1 11.2 3a7 7 0 0 0 9.8 9.8z"/></svg><svg className="i-sun" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true"><circle cx="12" cy="12" r="4"/><path d="M12 2v2M12 20v2M4.9 4.9l1.4 1.4M17.7 17.7l1.4 1.4M2 12h2M20 12h2M4.9 19.1l1.4-1.4M17.7 6.3l1.4-1.4"/></svg></button>
                        <a className="btn btn-primary" href="/welcome">Open the app</a>
          </div>
        </div>
      </header>

      <main id="main">
      {/* ============ 01 HERO ============ */}
      <section className="hero" id="top" data-chapter>
        <div className="wrap">
          <div className="hero-copy" data-hero-copy>
            <span className="eyebrow hero-in">Voice-first health help</span>
            <h1 className="words" aria-label="Health help in your language, just speak.">{/* split into words on the server so the entrance never flashes unsplit text */}<span className="w" aria-hidden="true" style={{ "--i": 0 } as React.CSSProperties}>Health</span>{" "}<span className="w" aria-hidden="true" style={{ "--i": 1 } as React.CSSProperties}>help</span>{" "}<span className="w" aria-hidden="true" style={{ "--i": 2 } as React.CSSProperties}>in</span>{" "}<span className="w" aria-hidden="true" style={{ "--i": 3 } as React.CSSProperties}>your</span>{" "}<span className="w" aria-hidden="true" style={{ "--i": 4 } as React.CSSProperties}>language,</span>{" "}<span className="w" aria-hidden="true" style={{ "--i": 5 } as React.CSSProperties}>just</span>{" "}<span className="w" aria-hidden="true" style={{ "--i": 6 } as React.CSSProperties}>speak.</span>{" "}</h1>
            <p className="lead hero-in d1">SushrutAI listens in Hindi, Bengali, English and other Indian languages, asks one careful question at a time, and tells you when something needs a doctor or an emergency call.</p>
            <div className="cta-row hero-in d2">
              <a className="btn btn-primary magnetic" href="/welcome">Start talking
                <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.4" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true"><path d="M5 12h14M13 6l6 6-6 6"/></svg></a>
              <a className="btn btn-ghost magnetic" href="#android">See the Android app</a>
            </div>
            <div className="hero-meta hero-in d3">
              <span>12 Indian languages on Android</span>
              <span>Web and Android</span>
              <span>Information, not a diagnosis</span>
            </div>
          </div>

          <div className="stage-wrap hero-in d1" data-hero-stage>
            <div className="orb-stage" id="orbStage">
              <div className="orb3d" id="orb3d">
                <div className="halo3d" aria-hidden="true"></div>
                <canvas id="sphere" aria-hidden="true"></canvas>
                <div className="ring spin" aria-hidden="true"></div><div className="ring r2 spin2" aria-hidden="true"></div>
                <canvas id="orb" aria-hidden="true"></canvas>
              </div>
              <div className="orbit-chip oc1" aria-hidden="true"><b></b><span lang="bn">বাবার মাথা ঘুরছে</span></div>
              <div className="orbit-chip oc2" aria-hidden="true"><b></b><span lang="hi">मुझे बुखार है</span></div>
              <div className="orbit-chip oc3" aria-hidden="true"><b></b><span>Listening…</span></div>
              <div className="state-pill" role="group" aria-label="Orb state">
                <button type="button" data-state="idle" aria-pressed="false">Idle</button>
                <button type="button" data-state="listening" aria-pressed="true">Listening</button>
                <button type="button" data-state="thinking" aria-pressed="false">Thinking</button>
                <button type="button" data-state="speaking" aria-pressed="false">Speaking</button>
              </div>
            </div>
          </div>
        </div>
        <div className="scroll-cue" aria-hidden="true"><span>Scroll</span><i></i></div>
      </section>

      {/* ============ LANGUAGE BAND ============ */}
      <section className="langs" id="languages" data-chapter aria-labelledby="langs-h">
        <p className="langs-label" id="langs-h">Speaks your language · 12 on Android</p>
        <div className="marquee" aria-hidden="true"><div className="track" id="langTrack"><span className="lg"><b>English</b><small></small></span><span className="lg"><b lang="hi">हिन्दी</b><small>Hindi</small></span><span className="lg"><b lang="bn">বাংলা</b><small>Bengali</small></span><span className="lg"><b lang="ta">தமிழ்</b><small>Tamil</small></span><span className="lg"><b lang="te">తెలుగు</b><small>Telugu</small></span><span className="lg"><b lang="mr">मराठी</b><small>Marathi</small></span><span className="lg"><b lang="gu">ગુજરાતી</b><small>Gujarati</small></span><span className="lg"><b lang="kn">ಕನ್ನಡ</b><small>Kannada</small></span><span className="lg"><b lang="ml">മലയാളം</b><small>Malayalam</small></span><span className="lg"><b lang="or">ଓଡ଼ିଆ</b><small>Odia</small></span><span className="lg"><b lang="pa">ਪੰਜਾਬੀ</b><small>Punjabi</small></span><span className="lg"><b lang="as">অসমীয়া</b><small>Assamese</small></span><span className="lg"><b>English</b><small></small></span><span className="lg"><b lang="hi">हिन्दी</b><small>Hindi</small></span><span className="lg"><b lang="bn">বাংলা</b><small>Bengali</small></span><span className="lg"><b lang="ta">தமிழ்</b><small>Tamil</small></span><span className="lg"><b lang="te">తెలుగు</b><small>Telugu</small></span><span className="lg"><b lang="mr">मराठी</b><small>Marathi</small></span><span className="lg"><b lang="gu">ગુજરાતી</b><small>Gujarati</small></span><span className="lg"><b lang="kn">ಕನ್ನಡ</b><small>Kannada</small></span><span className="lg"><b lang="ml">മലയാളം</b><small>Malayalam</small></span><span className="lg"><b lang="or">ଓଡ଼ିଆ</b><small>Odia</small></span><span className="lg"><b lang="pa">ਪੰਜਾਬੀ</b><small>Punjabi</small></span><span className="lg"><b lang="as">অসমীয়া</b><small>Assamese</small></span></div></div>
        <ul className="langs-static" id="langStatic" aria-label="Supported languages"><li className="lg"><b>English</b><small></small></li><li className="lg"><b lang="hi">हिन्दी</b><small>Hindi</small></li><li className="lg"><b lang="bn">বাংলা</b><small>Bengali</small></li><li className="lg"><b lang="ta">தமிழ்</b><small>Tamil</small></li><li className="lg"><b lang="te">తెలుగు</b><small>Telugu</small></li><li className="lg"><b lang="mr">मराठी</b><small>Marathi</small></li><li className="lg"><b lang="gu">ગુજરાતી</b><small>Gujarati</small></li><li className="lg"><b lang="kn">ಕನ್ನಡ</b><small>Kannada</small></li><li className="lg"><b lang="ml">മലയാളം</b><small>Malayalam</small></li><li className="lg"><b lang="or">ଓଡ଼ିଆ</b><small>Odia</small></li><li className="lg"><b lang="pa">ਪੰਜਾਬੀ</b><small>Punjabi</small></li><li className="lg"><b lang="as">অসমীয়া</b><small>Assamese</small></li></ul>
        <p className="sr">English, Hindi, Bengali, Tamil, Telugu, Marathi, Gujarati, Kannada, Malayalam, Odia, Punjabi and Assamese.</p>
      </section>

      {/* ============ STORY OPENING ============ */}
      <section className="statement" id="story" data-chapter>
        <div className="wrap">
          <p className="kicker fade"><span className="num">01</span> The first question</p>
          <p data-scrub><span className="wd">When</span> <span className="wd">someone</span> <span className="wd">you</span> <span className="wd">love</span> <span className="wd">falls</span> <span className="wd">ill,</span> <span className="wd">the</span> <span className="wd">first</span> <span className="wd">question</span> <span className="wd">is</span> <span className="wd">rarely</span> <span className="wd">in</span> <span className="wd">English.</span> <span className="wd">It</span> <span className="wd">is</span> <span className="wd">spoken,</span> <span className="wd">at</span> <span className="wd">home,</span> <span className="wd">in</span> <span className="wd">the</span> <span className="wd">language</span> <span className="wd">the</span> <span className="wd">family</span> <span className="wd">thinks</span> <span className="wd">in.</span></p>
          <p className="sub fade" style={{ "--d": ".2s" } as React.CSSProperties}>SushrutAI is built for that moment: you talk, it listens carefully, and it helps you decide what to do next.</p>
        </div>
      </section>

      {/* ============ 02 FEATURES: horizontal pinned ============ */}
      <section className="pin" id="features" data-chapter data-pin="h">
        <div className="stick feat-stick">
          <div className="wrap feat-head">
            <div>
              <p className="kicker fade"><span className="num">02</span> What SushrutAI does</p>
              <h2 className="lines" data-lines>From a spoken symptom to the right next step.</h2>
            </div>
            <div className="feat-count" aria-hidden="true"><b id="featNow">01</b> / 05</div>
          </div>
          <div className="hview">
            <div className="htrack" id="htrack">

              <article className="panel glass" data-tilt-host>
                <div className="p-copy">
                  <div className="p-top"><div className="ico"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true"><rect x="9" y="2" width="6" height="12" rx="3"/><path d="M5 10a7 7 0 0 0 14 0M12 17v5M8 22h8"/></svg></div>
                  <div className="pn">01</div></div>
                  <h3>Voice triage in Indian languages</h3>
                  <p>Speak naturally. SushrutAI asks follow-up questions one at a time, then explains possible causes, how urgent it is, which specialist to see and which tests to ask for. Talk live with Gemini Live voice.</p>
                </div>
                <div className="p-vis"><div className="tilt voice-lines" data-tilt>
                  <div className="vline layer" style={{ "--z": "60px" } as React.CSSProperties}><span className="lc" lang="bn">বাংলা</span><span className="tx" lang="bn">বাবার মাথা ঘুরছে, হাঁটুতে ব্যথা</span><div className="wave" aria-hidden="true"><i></i><i></i><i></i><i></i><i></i><i></i></div></div>
                  <div className="vline layer" style={{ "--z": "34px" } as React.CSSProperties}><span className="lc" lang="hi">हिन्दी</span><span className="tx" lang="hi">मुझे दो दिन से बुखार है</span></div>
                  <div className="vline layer" style={{ "--z": "12px" } as React.CSSProperties}><span className="lc">EN</span><span className="tx">Is this cough something to worry about?</span></div>
                </div></div>
              </article>

              <article className="panel glass sos" data-tilt-host>
                <div className="p-copy">
                  <div className="p-top"><div className="ico"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true"><path d="M12 3 2.5 20h19z"/><path d="M12 9v5M12 17.5v.5"/></svg></div>
                  <div className="pn">02</div></div>
                  <h3>Emergency red-flag screening</h3>
                  <p>Warning signs such as chest pain, stroke signs or self-harm are checked first, and you are guided to call 108 or 112, or Tele-MANAS 14416 for mental-health support. On Android these checks run on the phone, even offline.</p>
                  <div className="tags"><span className="tag">108 ambulance</span><span className="tag">112 emergency</span><span className="tag">14416 Tele-MANAS</span></div>
                </div>
                <div className="p-vis"><div className="tilt sos-vis" data-tilt>
                  <img className="mini-phone layer" style={{ "--z": "20px", margin: "0 auto" } as React.CSSProperties} src="/landing/android/phone-emergency.webp" width="720" height="1410" loading="lazy" alt="SushrutAI Android emergency screen for chest pain, with Call 108 and Call 112 buttons" />
                </div></div>
              </article>

              <article className="panel glass" data-tilt-host>
                <div className="p-copy">
                  <div className="p-top"><div className="ico"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true"><path d="M10.5 3.5a5 5 0 0 1 7 7l-7 7a5 5 0 0 1-7-7z"/><path d="M7 7l7 7"/></svg></div>
                  <div className="pn">03</div></div>
                  <h3>Medicines, understood</h3>
                  <p>Photograph a prescription, see each medicine explained, get reminders for doses, and find cheaper Jan Aushadhi options with the same salt.</p>
                </div>
                <div className="p-vis"><div className="tilt" data-tilt style={{ display: "grid", placeItems: "center" } as React.CSSProperties}>
                  <img className="mini-phone layer" style={{ "--z": "30px" } as React.CSSProperties} src="/landing/android/phone-prescription.webp" width="720" height="1410" loading="lazy" alt="SushrutAI Android screen reading a prescription photo into medicines, with a reminder set" />
                </div></div>
              </article>

              <article className="panel glass iris" data-tilt-host>
                <div className="p-copy">
                  <div className="p-top"><div className="ico"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true"><path d="M4 5a2 2 0 0 1 2-2h9l5 5v11a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2z"/><path d="M14 3v5h5M8 13h8M8 17h5"/></svg></div>
                  <div className="pn">04</div></div>
                  <h3>Your Digital Twin and records</h3>
                  <p>Keep lab reports, prescriptions, vitals and a health timeline together. Build a picture of your health over time, and download your health record as FHIR for your doctor.</p>
                </div>
                <div className="p-vis"><div className="tilt twin" data-tilt>
                  <div className="twin-row layer" style={{ "--z": "60px" } as React.CSSProperties}><span>Lab reports</span><span>Read and organised</span></div>
                  <div className="twin-row layer" style={{ "--z": "38px" } as React.CSSProperties}><span>Timeline</span><span>Symptoms over time</span></div>
                  <div className="twin-row layer" style={{ "--z": "16px" } as React.CSSProperties}><span>Export</span><span>FHIR health record</span></div>
                </div></div>
              </article>

              <article className="panel glass iris" id="family" data-tilt-host>
                <div className="p-copy">
                  <div className="p-top"><div className="ico"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true"><circle cx="9" cy="8" r="3.5"/><path d="M2.5 20a6.5 6.5 0 0 1 13 0"/><circle cx="17" cy="9" r="2.8"/><path d="M15.5 14.5a5 5 0 0 1 6 5"/></svg></div>
                  <div className="pn">05</div></div>
                  <h3>Care for the whole family</h3>
                  <p>Separate profiles for yourself, a parent or a child, so each person's medicines, records and reminders stay with them.</p>
                </div>
                <div className="p-vis"><div className="tilt fam-stack" data-tilt>
                  <div className="fam-card layer" style={{ "--z": "64px" } as React.CSSProperties}><span className="av" style={{ background: "#4FD1D9" } as React.CSSProperties}>M</span><div>Me<small>My medicines and records</small></div></div>
                  <div className="fam-card layer" style={{ "--z": "38px", marginLeft: "8%" } as React.CSSProperties}><span className="av" style={{ background: "#A99CFF" } as React.CSSProperties}>P</span><div>Parent<small>Their reminders, kept apart</small></div></div>
                  <div className="fam-card layer" style={{ "--z": "14px", marginLeft: "16%" } as React.CSSProperties}><span className="av" style={{ background: "#8BE6EB" } as React.CSSProperties}>C</span><div>Child<small>Vaccines and check-ups</small></div></div>
                </div></div>
              </article>

            </div>
          </div>
          <div className="wrap"><div className="feat-bar" aria-hidden="true"><i></i></div></div>
        </div>
      </section>

      {/* ============ 03 HOW IT WORKS ============ */}
      <section className="pin" id="how" data-chapter data-pin="how">
        <div className="stick how-stick">
          <div className="wrap how-grid">
            <div className="how-head">
              <p className="kicker fade"><span className="num">03</span> How it works</p>
              <h2 className="lines" data-lines>Three steps, in your own words.</h2>
              <div className="how-steps">
                <article className="hstep on" data-step="0"><div className="n">01</div><h3>Speak or type</h3><p>Tap the orb and describe what is wrong in your language, or type if you prefer.</p></article>
                <article className="hstep" data-step="1"><div className="n">02</div><h3>Answer a few questions</h3><p>Red-flag checks run first. Then SushrutAI asks one question at a time, like a careful first conversation.</p></article>
                <article className="hstep" data-step="2"><div className="n">03</div><h3>Get a clear next step</h3><p>See possible causes, urgency, the specialist and tests to ask about, plus a visit summary to share.</p></article>
              </div>
            </div>
            <div className="how-visual" aria-hidden="true">
              <div className="how-ring"></div>
              <div className="how-orb-back" id="howOrbBack"><canvas id="howOrb"></canvas></div>
              <div className="how-card glass" data-hcard="0">
                <div className="who">You · Bengali</div>
                <div className="bubble me" lang="bn">বাবার মাথা ঘুরছে, হাঁটুতে ব্যথা</div>
                <div className="wave" style={{ margin: "12px 0 0", justifyContent: "center" } as React.CSSProperties}><i></i><i></i><i></i><i></i><i></i><i></i></div>
              </div>
              <div className="how-card glass" data-hcard="1">
                <div className="who">SushrutAI asks</div>
                <div className="bubble bot">Is the dizziness there all the time, or only when standing up?</div>
                <div className="chips"><span className="chip">All the time</span><span className="chip">When standing</span><span className="chip">Not sure</span></div>
              </div>
              <div className="how-card glass" data-hcard="2">
                <div className="who">Next step</div>
                <div className="res"><span>Urgency</span><span>See a doctor soon</span></div>
                <div className="res"><span>Specialist</span><span>General physician</span></div>
                <div className="res"><span>Share</span><span>Visit summary</span></div>
              </div>
            </div>
          </div>
        </div>
      </section>

      {/* ============ 04 ANDROID ============ */}
      <section className="pin" id="android" data-chapter data-pin="android">
        <div className="stick and-stick">
          <div className="wrap and-grid">
            <div className="and-copy">
              <p className="kicker fade"><span className="num">04</span> SushrutAI for Android</p>
              <h2 className="lines" data-lines>Your health companion, in your pocket.</h2>
              <div className="and-slides">
                <div className="aslide on" data-aslide="0"><h3>Tap the orb and speak</h3><p>The voice home screen. Say how you feel in your language, or type it. Built with Kotlin and Jetpack Compose.</p></div>
                <div className="aslide" data-aslide="1"><h3>A careful conversation</h3><p>Gemini Live two-way voice, one question at a time, then cards for the doctor, the tests and a care plan, answered in your language.</p></div>
                <div className="aslide" data-aslide="2"><h3>Emergencies first, even offline</h3><p>Red-flag checks run inside the app before any AI model. Chest pain brings up Call 108 and Call 112. It opens the dialer and never calls by itself.</p></div>
                <div className="aslide" data-aslide="3"><h3>Prescriptions and reports, read</h3><p>Photograph a prescription or lab report. Medicines are read and explained, and reminders can be set for each dose.</p></div>
                <div className="aslide" data-aslide="4"><h3>Private, and shared by the family</h3><p>Profiles for a parent or child. Health data is encrypted with an Android Keystore key, and cloud AI needs your consent.</p></div>
              </div>
              <div className="and-facts" aria-label="Android app facts"><span>Android 8.0+</span><span>6.7 MB app</span><span>12 languages</span><span>Works offline for emergencies</span></div>
              <div className="and-actions">
                <a className="btn btn-ghost magnetic" href="https://github.com/NetRunnerXD/SushrutAI/blob/main/releases/SushrutAI-0.1.0.apk">Download the APK
                  <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.3" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true"><path d="M12 4v12M6 11l6 6 6-6M5 20h14"/></svg></a>
              </div>
              <div className="and-dots" aria-hidden="true"><i className="on"></i><i></i><i></i><i></i><i></i></div>
            </div>
            <div className="and-stage" id="andStage">
              <div className="and-floor" aria-hidden="true"></div>
              <div className="and-orbit" aria-hidden="true"></div>
              <figure className="phone" data-phone="0" style={{ margin: "0" } as React.CSSProperties}><img src="/landing/android/phone-home.webp" width="720" height="1417" alt="SushrutAI Android voice home screen: How are you feeling today?" /></figure>
              <figure className="phone" data-phone="1" style={{ margin: "0" } as React.CSSProperties}><img src="/landing/android/phone-consult.webp" width="720" height="1413" loading="lazy" alt="SushrutAI Android Hindi consultation with doctor and test cards" /></figure>
              <figure className="phone" data-phone="2" style={{ margin: "0" } as React.CSSProperties}><img src="/landing/android/phone-emergency.webp" width="720" height="1410" loading="lazy" alt="Emergency alert for chest pain, with Call 108 and Call 112" /></figure>
              <figure className="phone" data-phone="3" style={{ margin: "0" } as React.CSSProperties}><img src="/landing/android/phone-prescription.webp" width="720" height="1410" loading="lazy" alt="A prescription photo read into medicines, with a reminder" /></figure>
              <figure className="phone" data-phone="4" style={{ margin: "0" } as React.CSSProperties}><img src="/landing/android/phone-family.webp" width="720" height="1410" loading="lazy" alt="Family profiles: adding a parent" /></figure>
            </div>
          </div>
        </div>
      </section>

      {/* ============ CTA ============ */}
      <section className="cta" id="start" data-chapter>
        <div className="wrap">
          <div className="cta-box glass">
            <canvas data-orb-fixed aria-hidden="true"></canvas>
            <h2 className="lines" data-lines>Start with a conversation.</h2>
            <p className="fade" style={{ "--d": ".2s" } as React.CSSProperties}>Open SushrutAI, choose your language, and tell it how you feel.</p>
            <div className="cta-row fade" style={{ "--d": ".3s" } as React.CSSProperties}>
              <a className="btn btn-primary magnetic" href="/welcome">Open the web app</a>
              <a className="btn btn-ghost magnetic" href="https://github.com/NetRunnerXD/SushrutAI/blob/main/releases/SushrutAI-0.1.0.apk">Get the Android APK</a>
            </div>
          </div>
        </div>
      </section>
      </main>

      <footer>
        <div className="wrap">
          <div className="fb"><img src="/brand/logo-mark.png" alt="" width="30" height="30" />SushrutAI</div>
          <p className="disc"><span aria-hidden="true">⚕️</span><span>SushrutAI gives health information, <b>not a diagnosis</b> or prescription. In an emergency call 108 / 112. For mental-health support call Tele-MANAS 14416.</span></p>
        </div>
      </footer>
      <LandingMotion />
    </div>
  );
}
