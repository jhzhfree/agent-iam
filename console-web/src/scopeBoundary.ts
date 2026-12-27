type Boundary = {scopes:string;role_name:string|null;role_scopes:string|null;blocked?:string|null}
function contains(list:string|null|undefined,scope:string){
 return typeof list==='string'&&list.split(/\s+/).includes(scope)
}
export function boundaryIssues(m:Boundary,scope:string){
 const gaps:string[]=[]
 if(!contains(m.scopes,scope))gaps.push('pathBinding')
 if(m.role_name!=null&&!contains(m.role_scopes,scope))gaps.push('pathRole')
 if(contains(m.blocked,scope))gaps.push('pathConflict')
 return gaps
}
