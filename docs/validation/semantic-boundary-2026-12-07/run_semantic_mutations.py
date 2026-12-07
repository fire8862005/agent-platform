from pathlib import Path
import json,sys
from run_behavior_tests import run,RUN
variants=json.loads((RUN/'semantic-mutations.json').read_text(encoding='utf-8'))
groups=list(dict.fromkeys(v[0] for v in variants))
for group in groups:
 print('BASELINE',group,flush=True)
 if run(group)!=0: raise RuntimeError('baseline failed: '+group)
results=[]
for group,file,old,new in variants:
 print('MUTATION',group,old,flush=True)
 code=run(group,(file,old,new))
 results.append(dict(group=group,file=file,old=old,new=new,exit=code,status='killed' if code==1 else 'compile-error' if code==2 else 'survived'))
(RUN/'semantic-mutation-results.json').write_text(json.dumps(results,ensure_ascii=False,indent=2),encoding='utf-8',newline='\n')
print(json.dumps(results,ensure_ascii=False,indent=2))
sys.exit(0 if all(v['status']=='killed' for v in results) else 1)
