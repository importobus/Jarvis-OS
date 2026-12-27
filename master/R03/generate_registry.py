from pathlib import Path
import json,csv
root=Path(__file__).resolve().parents[2];base=root/'master/R02';out=root/'master/R03'
r=json.loads((base/'registry.json').read_text())
routes={
1:('existing','HomeTabController.kt','MainActivity.selectTab(0)','Home retained'),
2:('integrated','UnifiedHub.kt','focusDraft','Editable draft; no auto-send'),
3:('existing','JarvisAssistActivity.kt','Intent','Existing overlay'),
4:('integrated','HomeTabController.kt','OrganismStateBus.localTaskActive','Existing system settings and core state integration'),
5:('partial','UnifiedHub.kt','route(5)','Fresh cached external screen, draft explanation, focused exact selection'),
6:('integrated','UnifiedHub.kt','route(6)','Scheduled campaigns and local run launcher'),
7:('integrated','UnifiedTaskRuntime.kt','history','Run metadata and interruptions; no retained result body'),
8:('existing+','SessionWorkspace.kt','open','Secure in-app modal; system overlay not added'),
9:('partial','SessionWorkspace.kt','open','Two references and responsive arrangement; external split requested only via browser'),
10:('partial','ResearchBrowserSheet.kt','show','User-directed HTTPS, opt-in JS, links, text, search, resize, adjacent intent'),
11:('integrated','SessionWorkspace.kt','appendReference','Two references with source URLs; no semantic research agent'),
12:('integrated','UnifiedHub.kt','runner(COMPARE)','Local text comparison; no semantic equivalence check'),
13:('partial','UnifiedHub.kt','skills','Existing skills list/teach/export entry; no model training'),
14:('partial','UnifiedHub.kt','route(14)','Prepare existing teach command; user sends explicitly'),
15:('partial','UnifiedHub.kt','route(15)','Existing calibrated targets; page map settings route'),
16:('partial','UnifiedHub.kt','route(16)','Existing page map counts; no learned compatibility score'),
17:('integrated','UnifiedRecipePanels.kt','recipes','Existing SQLite local recipe lifecycle GUI'),
18:('integrated','MemoryReviewSheet.kt','show','Recall/save/edit/delete + in-session undo edit'),
19:('existing','WorkVaultSheets.kt','EntityVaultHubSheet.show','Existing vault'),
20:('existing+','UnifiedLocalSearchSheet.kt','show','Existing search plus multi-term recall in local runner'),
21:('existing','InteractiveInboxSheet.kt','show','Existing inbox'),
22:('existing','InteractiveInboxSheet.kt','show','Existing composer; no new sending path'),
23:('existing','JarvisAssistActivity.kt','Intent','Gemini Live retained'),
24:('integrated','UnifiedRecipePanels.kt','reminders','Notification-only scheduling/cancel/list'),
25:('existing','AutoReplyRulesSheet.kt','show','Existing rules'),
26:('existing','OnboardingDialog.kt','show','Existing onboarding'),
27:('existing','SystemTabController.kt','btnOpenA11y','Existing permission settings focus'),
28:('existing','PrivacyTrustDialog.kt','show','Existing privacy dialog'),
29:('integrated','UnifiedHub.kt','route(29)','Local model bridge / query, Gemini settings, voice packs'),
30:('integrated','UnifiedHub.kt','route(30)','Live local telemetry; no new profiler'),
31:('existing','SystemTabController.kt','etBackupPass','Existing backup settings focus'),
32:('existing','SystemTabController.kt','accDevDrawerHeader','Existing diagnostics drawer focus')
}
bindings={
'ui.inspect':('partial','UnifiedHub.route(5)','Recent screen text only'),
'ui.tap':('partial','ActionEngine.clickVisibleItemByText','R03 hybrid path and current-window check; no device proof'),
'ui.swipe':('partial','ActionEngine.scrollCurrentScreen','Window-bounded legacy path'),
'ui.scroll':('partial','ActionEngine.scrollCurrentScreen','Existing window-bound path; actual phone pending'),
'ui.verify':('partial','ActionEngine.captureScreenSignature','Signature heuristic, exact selection confirmation'),
'text.read':('partial','ResearchBrowserSheet.show / ActionEngine.getFreshExternalSnapshot','Visible DOM text or cached screen'),
'text.select':('bound','ActionEngine.selectExactFocusedText','Explicit user confirm, active focused editable field, unique exact substring'),
'text.insert':('bound','UnifiedHub.focusDraft','Append only, no send'),
'text.extract':('bound','ResearchBrowserSheet.show','User-reviewed visible DOM text'),
'window.inspect':('partial','ActionEngine.getForegroundContext','Last target and editable state'),
'link.open':('bound','ResearchBrowserSheet.show','User-directed HTTPS only'),
'memory.search':('bound','UnifiedTaskRuntime SEARCH','Bounded recall score plus existing DB'),
'memory.save':('bound','UnifiedTaskRuntime SAVE','Explicit confirmation plus SQLite read-after-write'),
'memory.update':('bound','MemoryReviewSheet.show','Conditional id/content match'),
'memory.review':('bound','MemoryReviewSheet.show','Search and view records; edit undo'),
'context.retrieve':('partial','UnifiedTaskRuntime SEARCH','Local lexical retrieval, no embeddings'),
'context.pin':('bound','SessionWorkspace.appendReference','Transient A/B'),
'knowledge.compare':('bound','UnifiedTaskRuntime COMPARE','Exact line comparison'),
'knowledge.extract':('partial','ResearchBrowserSheet.show','Visible text/link extraction; user-reviewed'),
'browser.open':('bound','ResearchBrowserSheet.show','User enters HTTPS URL'),
'browser.search':('partial','WebView.findAllAsync','Find in current page; no search engine integration'),
'browser.inspect':('bound','ResearchBrowserSheet.show','Fixed JS link inspector; explicit JS opt-in'),
'browser.extract':('bound','ResearchBrowserSheet.show','Page text into user review'),
'browser.click':('partial','ResearchBrowserSheet.show','Explicit link selection and manual touch; no autonomous DOM action'),
'browser.scroll':('partial','ResearchBrowserSheet.show','Manual WebView scrolling; no autonomous scrolling'),
'browser.compare':('partial','SessionWorkspace.open','Compare captured page text as lines'),
'message.followup':('partial','UnifiedRecipePanels.reminders','Notification-only, no message delivery'),
'task.create':('bound','UnifiedTaskRuntime.submit','Five local tools; existing reminder creation'),
'task.cancel':('bound','UnifiedTaskRuntime.cancel','Read-result wait cancellation; cannot undo running write'),
'task.status':('bound','UnifiedTaskRuntime.history','Bounded metadata history'),
'skill.find':('bound','UnifiedTaskRuntime SKILLS','Existing skill list'),
'skill.rehearse':('partial','UnifiedRecipePanels.recipes','Existing local recipe dry-run; app skill teach remains existing'),
'automation.create':('partial','UnifiedRecipePanels.recipes','Local read-only recipe draft'),
'automation.disable':('partial','ActionEngine.stopAll','Existing emergency stop, no universal automation lifecycle'),
'workspace.open':('bound','SessionWorkspace.open','Secure local workspace'),
'workspace.float':('partial','SessionWorkspace.open','In-app modal only'),
'workspace.split':('partial','SessionWorkspace.open','Wide two-pane notes; Android adjacent launch request'),
'workspace.pin':('bound','SessionWorkspace.appendReference','Transient source excerpt'),
'workspace.resize':('partial','ResearchBrowserSheet.show','Toggle WebView height only'),
'workspace.collapse':('bound','SessionWorkspace.open','Dismiss and retain session refs'),
'workspace.restore':('bound','SessionWorkspace.open','Retain within Activity, no process restart restore'),
'workspace.insert_result':('bound','UnifiedHub.focusDraft','Append result, explicit user send')
}
innov=[
("Semantic Bookmark","partial","Decision memory with IDs and lexical recall; no semantic vector index"),
("Context Pin","bound","A/B reference capture and source URL"),
("Explain My Screen","partial","Prepares a draft from recent external screen; user sends manually"),
("Action Preview","partial","Local save, reminder, delete and text selection confirmations; no global policy gate"),
("Task Handoff","partial","Append selected result to command; no cross-agent execution transfer"),
("Undo Journal","partial","One-step memory edit undo within sheet; no global undo journal"),
("Personal Command Aliases","bound","Up to 30 aliases for five allowlisted local tools; never auto-run"),
("Universal Command Palette","bound","32 searchable native destinations, groups and aliases"),
("Capability Discovery","partial","Hub routes and local task metadata; full dynamic readiness missing"),
("Session Timeline","bound","100 run metadata entries, interrupted state, clear"),
("App Compatibility Profile","partial","Known app page maps, hybrid gesture policy; no full compatibility scoring"),
("Visual Anchor Memory","partial","Existing calibration list and visual anchor lookup"),
("Context Diff","bound","Line comparison; no semantic diff"),
("Research Evidence Board","partial","Two source-labelled references; no multi-document provenance graph"),
("Personal Focus Profiles","partial","Saved initial center group and compact spacing; no system-wide modes"),
("Safe Rehearsal","bound","Native panel for existing read-only recipe dry-run before approval"),
("Task Templates","bound","Existing local recipes with GUI draft, test, approve, run"),
("Accessibility Companion","partial","Exact selection, existing settings, 48dp buttons; TalkBack untested"),
("Local Knowledge Packs","pending","Existing vault and memory; separate offline pack import/index missing"),
("Adaptive Interaction Density","partial","Responsive hub and font-scale columns; adaptive system-wide UI pending")
]
assert len(innov)==20
for idx,item in enumerate(r['surfaces'],1):
 state,f,anchor,note=routes[item['id']]
 item['r03']={'status':state,'file':'app/src/main/java/com/jarvis/os/'+f,'entry':anchor,'limitations':note,'device_status':'NOT_RUN'}
for item in r['tools']:
 status,anchor,note=bindings.get(item['id'],('legacy candidate','R02 candidate: '+str(item['candidate']),'No new callable adapter; review inherited implementation'))
 item['r03']={'status':status,'entry':anchor,'limitations':note,'model_registration':'not registered by R03','device_status':'NOT_RUN'}
r['revision']='R03'
r['provenance']+=' R03 preserves exact identifiers from R02; 20 innovation names recovered from earlier project conversation; route labels describe implementation scope, not verified device behavior.'
r['innovations']=[dict(id=f'I{i:02}',name=n,status=s,scope=d,device_status='NOT_RUN') for i,(n,s,d) in enumerate(innov,1)]
(out/'registry.json').write_text(json.dumps(r,ensure_ascii=False,indent=2))
with (out/'surface_bindings.csv').open('w',newline='') as f:
 w=csv.writer(f);w.writerow(['id','name','implementation','file','entry','limits','device']);w.writerows([[x['id'],x['name'],x['r03']['status'],x['r03']['file'],x['r03']['entry'],x['r03']['limitations'],x['r03']['device_status']] for x in r['surfaces']])
with (out/'tool_bindings.csv').open('w',newline='') as f:
 w=csv.writer(f);w.writerow(['id','status','entry','limits','model_registration','device']);w.writerows([[x['id'],x['r03']['status'],x['r03']['entry'],x['r03']['limitations'],x['r03']['model_registration'],x['r03']['device_status']] for x in r['tools']])
with (out/'innovations.csv').open('w',newline='') as f:
 w=csv.DictWriter(f,fieldnames=list(r['innovations'][0]));w.writeheader();w.writerows(r['innovations'])
from collections import Counter
print('Surfaces:',Counter(x['r03']['status'] for x in r['surfaces']))
print('Tools:',Counter(x['r03']['status'] for x in r['tools']))
print('Innovations:',Counter(x['status'] for x in r['innovations']))
