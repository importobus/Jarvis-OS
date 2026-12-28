const {chromium}=require('playwright');
const {pathToFileURL}=require('url');
const path=require('path');
(async()=>{
 const browser=await chromium.launch({headless:true,executablePath:process.env.CHROMIUM_PATH||undefined,args:['--no-sandbox']});
 try {
  const page=await browser.newPage({viewport:{width:390,height:844}}),errors=[];
  page.on('pageerror',e=>errors.push(e.message));
  await page.goto(pathToFileURL(path.join(__dirname,'directions.html')).href);
  for(const mode of ['living','minimal','spatial']){
   await page.locator('[data-mode='+mode+']').click();
   for(let i=0;i<5;i++){
    await page.locator('#nav button').nth(i).click();
    const items=page.locator('#list button');
    if(!(await items.count()))throw Error('Empty domain');
    await items.last().click();
    if(!(await page.locator('#detail code').innerText()))throw Error('Missing binding');
   }
   if(await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth))throw Error('overflow '+mode);
  }
  await page.locator('#search').fill('Gemini');
  if(!(await page.locator('#list button').count()))throw Error('search');
  await page.locator('#language').click();
  if(await page.locator('html').getAttribute('dir')!=='ltr')throw Error('language');
  await page.locator('#search').fill('');
  await page.setViewportSize({width:1024,height:768});
  await page.locator('[data-mode=spatial]').click();
  if(await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth))throw Error('desktop overflow');
  if(errors.length)throw Error(errors.join('; '));
  console.log('PASS: 3 modes × 5 domains, 15 detail routes, search, RTL/LTR, mobile/desktop overflow, zero page errors');
 } finally {await browser.close()}
})().catch(e=>{console.error(e);process.exit(1)})
