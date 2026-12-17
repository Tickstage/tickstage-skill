"use strict";
// The caller owns the replay clock. Every render reads a complete pose snapshot.
function createStudioView(canvas, scene, refresh, fallback) {
  const gl=canvas.getContext("webgl2",{alpha:false,antialias:true,powerPreference:"low-power"});
  if(!gl)throw new Error("当前浏览器无法使用 WebGL 2");
  const {assets,frames}=scene;
  const emissions=frames.map(()=>[]);
  for(const e of scene.emissions??[])emissions[e.tick].push(e);
  const dot=(a,b)=>a[0]*b[0]+a[1]*b[1]+a[2]*b[2];
  const add=(a,b)=>a.map((n,i)=>n+b[i]);
  const sub=(a,b)=>a.map((n,i)=>n-b[i]);
  const mul=(a,k)=>a.map(n=>n*k);
  const clamp=(v,lo,hi)=>Math.max(lo,Math.min(hi,v));
  const buffers=[], programs=[], textures=new Map(), models=new Map();
  let disposed=false, ready=false, yaw, pitch, zoom;
  function reset(){
    yaw=.55; pitch=.51; zoom=1;
  }
  reset();
  function fail(message){
    if(disposed)return;
    dispose();
    fallback(message);
  }
  function dispose(){
    if(disposed)return;
    disposed=true;
    for(const program of programs)gl.deleteProgram(program);
    for(const buffer of buffers)gl.deleteBuffer(buffer);
    for(const texture of textures.values())gl.deleteTexture(texture);
  }
  canvas.addEventListener("webglcontextlost",()=>fail("显卡上下文已丢失"),{once:true});

  // Column vectors of R(q) · S, with a camera-facing basis for billboard modes.
  function basis(heading,elevation){
    const x=Math.sin(heading),z=Math.cos(heading),u=Math.sin(elevation),v=Math.cos(elevation);
    return [[z,0,-x],[-x*u,v,-z*u],[x*v,u,z*v]];
  }
  function rotate(columns,p){
    return [0,1,2].map(i=>columns[0][i]*p[0]+columns[1][i]*p[1]+columns[2][i]*p[2]);
  }
  function transform(pose) {
    const [x,y,z,w]=pose.rotation;
    let axes=[
      [1-2*(y*y+z*z),2*(x*y+z*w),2*(x*z-y*w)],
      [2*(x*y-z*w),1-2*(x*x+z*z),2*(y*z+x*w)],
      [2*(x*z+y*w),2*(y*z-x*w),1-2*(x*x+y*y)]
    ];
    if(pose.billboard && pose.billboard!=="fixed"){
      const face=basis(pose.billboard==="horizontal"?0:yaw,pose.billboard==="vertical"?0:pitch);
      axes=axes.map(axis=>rotate(face,axis));
    }
    return axes.map((axis,i)=>mul(axis,pose.scale[i]));
  }
  function compile(vertex,fragment,names){
    const program=gl.createProgram();
    programs.push(program);
    for(const [type,source] of [[gl.VERTEX_SHADER,vertex],[gl.FRAGMENT_SHADER,fragment]]){
      const shader=gl.createShader(type);
      gl.shaderSource(shader,"#version 300 es\nprecision highp float;\n"+source);
      gl.compileShader(shader);
      if(!gl.getShaderParameter(shader,gl.COMPILE_STATUS)){
        const error=gl.getShaderInfoLog(shader);
        gl.deleteShader(shader);
        throw new Error(error);
      }
      gl.attachShader(program,shader);gl.deleteShader(shader);
    }
    gl.linkProgram(program);
    if(!gl.getProgramParameter(program,gl.LINK_STATUS))throw new Error(gl.getProgramInfoLog(program));
    const shader={program};
    for(const name of names.split(" "))shader[name]=gl.getUniformLocation(program,name);
    return shader;
  }

  const camera=`
    uniform mat3 view;
    uniform vec2 lens;
    uniform float distanceToCenter;
    uniform vec2 shift;
    vec4 project(vec3 offset){
      vec3 p=offset*view;
      float depth=distanceToCenter-p.z;
      // Near and far planes scale with the orbit distance.
      return vec4(p.xy*lens+shift*depth,depth*1.001-distanceToCenter*.01,depth);
    }`;
  let grid,mark,surface,points,stream;
  function shaders() {
    grid=compile(`
      out vec2 uv;
      void main(){
        uv=vec2((gl_VertexID<<1)&2,gl_VertexID&2)*2.-1.;
        gl_Position=vec4(uv,0.,1.);
      }`,`
      in vec2 uv;
      uniform vec3 eye;
      uniform mat3 view;
      uniform vec2 lens;
      uniform vec2 shift;
      uniform float floorY;
      uniform float spacing;
      out vec4 color;
      float lines(vec2 p) {
        vec2 width=max(fwidth(p),vec2(0.00001));
        vec2 d=abs(fract(p-.5)-.5)/width;
        vec2 ink=(1.-smoothstep(vec2(0.),vec2(1.),d))*(1.-smoothstep(vec2(.2),vec2(.5),width));
        return max(ink.x,ink.y);
      }
      void main(){
        vec3 ray=view*vec3((uv-shift)/lens,-1.);
        float t=(eye.y-floorY)/(max(-ray.y,.0001));
        vec2 pos=(eye.xz+t*ray.xz)/spacing;
        float intensity=.040*lines(pos*4.)+.112*lines(pos);
        float fade=smoothstep(.01,.23,-ray.y)*(1.-smoothstep(6.,42.,t/spacing));
        vec3 base=mix(vec3(.029,.061,.105),vec3(.078,.155,.222),
                      exp(-1.5*dot(uv,uv)));
        color=vec4(base+fade*(vec3(.009,.018,.028)+vec3(.38,.64,.82)*intensity),1.);
      }`, "view eye lens shift floorY spacing");
    mark=compile(camera+`
      uniform vec3 anchor;
      uniform float size;
      void main(){gl_Position=project(anchor);gl_PointSize=size;}`,`
      out vec4 color;
      void main(){
        vec2 p=abs(gl_PointCoord-.5)*2.;
        float d=length(p);
        float halo=1.-smoothstep(.03,.115,abs(d-.65));
        float crosshair=(1.-smoothstep(.025,.1,min(p.x,p.y)))*smoothstep(.28,.49,d);
        color=vec4(.35,.88,1.,max(halo*.65,max(crosshair,.9*(1.-smoothstep(.08,.17,d)))));
      }`, "view lens shift distanceToCenter anchor size");
    points=compile(camera+`
      layout(location=0) in vec3 offset;
      layout(location=1) in vec4 tint;
      layout(location=2) in float size;
      out vec4 shade;
      void main(){
        gl_Position=project(offset);
        gl_PointSize=size;
        shade=tint;
      }`,`
      in vec4 shade;
      out vec4 color;
      void main(){
        float d=length(gl_PointCoord-.5)*2.;
        float energy=exp(-5.*d*d);
        color=vec4(shade.rgb+vec3(.42)*energy,shade.a*(energy+.55*exp(-24.*d*d)));
      }`, "view lens distanceToCenter shift");
    stream=gl.createBuffer();
    buffers.push(stream);
    surface=compile(camera+`
      layout(location=0) in vec3 position;
      layout(location=1) in vec2 texCoord;
      uniform mat3 transform;
      uniform vec3 offset;
      out vec2 uv;
      out vec3 pos;
      void main(){
        pos=transform*position;
        gl_Position=project(pos+offset);
        uv=texCoord;
      }`,`
      in vec2 uv;
      in vec3 pos;
      uniform sampler2D image;
      uniform float light;
      uniform bool transparent;
      out vec4 color;
      void main(){
        vec4 pixel=texture(image,uv);
        vec3 normal=normalize(cross(dFdx(pos),dFdy(pos)));
        if(pixel.a<.002 || (pixel.a<.999)!=transparent)discard;
        float key=max(0.,dot(normal,normalize(vec3(-.45,.82,.38))));
        float fill=max(0.,dot(normal,normalize(vec3(.8,.26,-.45))));
        vec3 diffuse=vec3(.68+.32*key)+vec3(.08,.11,.14)*fill;
        vec3 tint=mix(diffuse*.72,vec3(.48)+diffuse*.55,light);
        color=vec4(pixel.rgb*tint,pixel.a);
      }`, "view lens shift distanceToCenter transform offset light transparent");
  }

  async function texture(id,png){
    const image=new Image();
    image.src="data:image/png;base64,"+png;
    await image.decode();
    if(disposed)return;
    if(Math.max(image.naturalWidth,image.naturalHeight)>gl.getParameter(gl.MAX_TEXTURE_SIZE))
      throw new Error("纹理超出显卡尺寸限制");
    const handle=gl.createTexture();
    textures.set(id,handle);
    gl.bindTexture(gl.TEXTURE_2D,handle);
    // PNG rows and exported UVs both start at the top. Do not invert V.
    gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL,false);
    gl.texImage2D(gl.TEXTURE_2D,0,gl.RGBA,gl.RGBA,gl.UNSIGNED_BYTE,image);
    for(const axis of [gl.TEXTURE_WRAP_S,gl.TEXTURE_WRAP_T])
      gl.texParameteri(gl.TEXTURE_2D,axis,gl.CLAMP_TO_EDGE);
    gl.texParameteri(gl.TEXTURE_2D,gl.TEXTURE_MAG_FILTER,gl.NEAREST);
    gl.texParameteri(gl.TEXTURE_2D,gl.TEXTURE_MIN_FILTER,gl.NEAREST);
    if(gl.getError()!==gl.NO_ERROR)throw new Error("纹理上传失败");
  }
  function geometry({texture,vertices}){
    if(!vertices.length||vertices.length%15||!Object.hasOwn(assets.textures,texture))
      throw new Error("模型的几何或纹理数据不完整");
    const buffer=gl.createBuffer();
    buffers.push(buffer);
    gl.bindBuffer(gl.ARRAY_BUFFER,buffer);
    gl.bufferData(gl.ARRAY_BUFFER,new Float32Array(vertices),gl.STATIC_DRAW);
    const lo=[Infinity,Infinity,Infinity],hi=[-Infinity,-Infinity,-Infinity];
    for(let j=0;j<vertices.length;j+=5)for(let i=0;i<3;i++){
      lo[i]=Math.min(lo[i],vertices[j+i]);hi[i]=Math.max(hi[i],vertices[j+i]);
    }
    return {buffer,texture,count:vertices.length/5,center:mul(add(lo,hi),.5),half:mul(sub(hi,lo),.5)};
  }
  function load(){
    shaders();
    for(const [id,meshes] of Object.entries(assets.models)){
      const parts=meshes.map(geometry);
      const lo=[Infinity,Infinity,Infinity],hi=[-Infinity,-Infinity,-Infinity];
      for(const m of parts)for(let i=0;i<3;i++){
        lo[i]=Math.min(lo[i],m.center[i]-m.half[i]);
        hi[i]=Math.max(hi[i],m.center[i]+m.half[i]);
      }
      const corners=Array.from({length:8},(_,k)=>lo.map((n,i)=>(k&(1<<i))?hi[i]:n));
      models.set(id,{parts,corners});
    }
    if(gl.getError()!==gl.NO_ERROR)throw new Error("无法装入模型");
    Promise.all(Object.entries(assets.textures).map(([id,png])=>texture(id,png))).then(()=>{
      if(disposed)return;
      ready=true;refresh();
    }).catch(()=>fail("无法载入内嵌纹理"));
  }

  // Frame the entire uninterrupted effect, so the camera does not zoom with each animation key.
  function analyze(){
    const views=[];
    let best=-1,score=-1,view;
    for(let t=0;t<frames.length;t++){
      const poses=frames[t];
      if(!poses.length&&!emissions[t].length){view=null;continue}
      if(!view)view={lo:[Infinity,Infinity,Infinity],hi:[-Infinity,-Infinity,-Infinity],ground:Infinity,points:[]};
      views[t]=view;
      let scale=0,count=0;
      for(const p of poses){
        const model=models.get(p.model);
        if(!model?.parts.length)throw new Error("缺少模型 "+p.model);
        const axes=transform(p);
        view.ground=Math.min(view.ground,p.anchor[1]);
        for(const corner of model.corners){
          const v=add(p.position,rotate(axes,corner));
          view.points.push(...v);
          for(let i=0;i<3;i++){
            view.lo[i]=Math.min(view.lo[i],v[i]);
            view.hi[i]=Math.max(view.hi[i],v[i]);
          }
        }
        const size=Math.hypot(...p.scale)+Math.abs(p.position[1]-p.anchor[1])*.5;
        if(size>.0001){scale+=size;count++}
      }
      for(const e of emissions[t]){
        const v=e.position;
        view.ground=Math.min(view.ground,v[1]);
        view.points.push(...v);
        for(let i=0;i<3;i++){
          view.lo[i]=Math.min(view.lo[i],v[i]);view.hi[i]=Math.max(view.hi[i],v[i]);
        }
      }
      if(!count&&!emissions[t].length)continue;
      // Prefer many active entities at full scale rather than the first tiny spawn frame.
      const density=Math.min(emissions[t].length/24,1);
      const rank=count+scale/(scale+1)+.12*density-.07*Math.abs(t/frames.length-.55);
      if(rank>score){best=t;score=rank}
    }
    return {best,views};
  }

  // Project oriented corners from the whole animation to keep a stable, close framing.
  function framing(episode,view,width,height) {
    const {lo,hi,points}=episode;
    const center=mul(add(lo,hi),.5),size=Math.max(.1,...mul(sub(hi,lo),.5));
    const distance=size*4.5;
    const [right,up,back]=view;
    let left=Infinity,bottom=Infinity,r=-Infinity,top=-Infinity;
    for(let i=0;i<points.length;i+=3){
      const x=points[i]-center[0],y=points[i+1]-center[1],z=points[i+2]-center[2];
      const d=distance-x*back[0]-y*back[1]-z*back[2];
      const u=(x*right[0]+y*right[1]+z*right[2])/d;
      const v=(x*up[0]+y*up[1]+z*up[2])/d;
      left=Math.min(left,u);r=Math.max(r,u);bottom=Math.min(bottom,v);top=Math.max(top,v);
    }
    const ratio=width/height;
    const vertical=clamp(1-134/height,.52,.78);
    const focal=Math.min(8,1.68*ratio/Math.max(.01,r-left),vertical*2/Math.max(.01,top-bottom));
    return {center,size,distance,lens:[focal/ratio,focal],cx:(left+r)/2,cy:(top+bottom)/2};
  }

  // Mark actual emitter origins. The three-tick fade is a visual aid; no client random offsets are replayed.
  const scratch=new Float32Array(8*16384);
  function drawOrigins(tick,center,dpr,use) {
    let n=0;
    for(let age=0;age<=3&&age<=tick;age++){
      const bucket=emissions[tick-age];
      for(const e of bucket){
        const color=e.color??[.6,.88,1], end=e.toColor??color;
        for(let i=0;i<3;i++)scratch[n++]=e.position[i]-center[i];
        for(let i=0;i<3;i++)scratch[n++]=color[i]+(end[i]-color[i])*age/3;
        scratch[n++]=[1,.64,.38,.2][age];
        scratch[n++]=dpr*clamp(14*e.size+2*Math.log2(1+e.count),9,32);
      }
    }
    if(!n)return;
    use(points);
    gl.bindBuffer(gl.ARRAY_BUFFER,stream);
    gl.bufferData(gl.ARRAY_BUFFER,scratch.subarray(0,n),gl.STREAM_DRAW);
    gl.enableVertexAttribArray(2);
    gl.vertexAttribPointer(0,3,gl.FLOAT,false,32,0);
    gl.vertexAttribPointer(1,4,gl.FLOAT,false,32,12);
    gl.vertexAttribPointer(2,1,gl.FLOAT,false,32,28);
    gl.blendFunc(gl.SRC_ALPHA,gl.ONE);
    gl.drawArrays(gl.POINTS,0,n/8);
    gl.disableVertexAttribArray(2);
  }

  let analysis;
  try{load();analysis=analyze()}catch(error){dispose();throw error}
  const {best,views}=analysis;
  let framingKey=null,framed;
  function draw(tick){
    const poses=frames[tick];
    const cameraFrame=views[tick]??views[best];
    if(!cameraFrame||disposed)return;
    const dpr=Math.min(devicePixelRatio||1,2);
    const w=Math.max(1,Math.round(canvas.clientWidth*dpr)),h=Math.max(1,Math.round(canvas.clientHeight*dpr));
    if(canvas.width!==w||canvas.height!==h){canvas.width=w;canvas.height=h}
    gl.viewport(0,0,w,h);
    const view=basis(yaw,pitch),back=view[2];
    if(!framingKey||framingKey.episode!==cameraFrame||framingKey.w!==w||framingKey.h!==h
        ||framingKey.yaw!==yaw||framingKey.pitch!==pitch){
      framed=framing(cameraFrame,view,canvas.clientWidth,canvas.clientHeight);
      framingKey={episode:cameraFrame,w,h,yaw,pitch};
    }
    const {center,size,distance,cx,cy}=framed;
    const lens=mul(framed.lens,zoom),shift=[-cx*lens[0],-cy*lens[1]];
    const eye=add(center,mul(back,distance));
    const matrix=view.flat();
    function use(shader){
      gl.useProgram(shader.program);
      gl.uniformMatrix3fv(shader.view,false,matrix);
      gl.uniform2fv(shader.lens,lens);gl.uniform2fv(shader.shift,shift);
      if(shader.distanceToCenter)gl.uniform1f(shader.distanceToCenter,distance);
    }
    gl.depthMask(true);
    gl.clear(gl.DEPTH_BUFFER_BIT);
    gl.disable(gl.DEPTH_TEST);
    gl.disable(gl.BLEND);
    use(grid);
    gl.uniform3fv(grid.eye,eye);
    gl.uniform1f(grid.floorY,cameraFrame.ground);
    gl.uniform1f(grid.spacing,2**Math.floor(Math.log2(Math.max(.5,size/2))));
    gl.drawArrays(gl.TRIANGLES,0,3);

    gl.enable(gl.BLEND);
    gl.blendFunc(gl.SRC_ALPHA,gl.ONE_MINUS_SRC_ALPHA);
    use(mark);
    gl.uniform1f(mark.size,dpr*22);
    const anchors=new Set();
    for(const p of poses){
      const key=p.anchor.join(",");
      if(anchors.has(key))continue;
      anchors.add(key);
      gl.uniform3fv(mark.anchor,sub(p.anchor,center));
      gl.drawArrays(gl.POINTS,0,1);
    }
    if(!ready)return;
    const batch=[];
    for(const p of poses){
      const axes=transform(p), offset=sub(p.position,center);
      const matrix=axes.flat();
      for(const mesh of models.get(p.model).parts){
        const depth=dot(back,add(offset,rotate(axes,mesh.center)));
        batch.push({mesh,matrix,offset,depth,light:(p.brightness??11)/15});
      }
    }
    use(surface);
    gl.enable(gl.DEPTH_TEST);
    gl.depthFunc(gl.LEQUAL);
    gl.enableVertexAttribArray(0);gl.enableVertexAttribArray(1);
    function meshPass(transparent){
      gl.uniform1i(surface.transparent,transparent?1:0);
      for(const {mesh,matrix,offset,light} of batch){
        gl.bindBuffer(gl.ARRAY_BUFFER,mesh.buffer);
        gl.vertexAttribPointer(0,3,gl.FLOAT,false,20,0);
        gl.vertexAttribPointer(1,2,gl.FLOAT,false,20,12);
        gl.bindTexture(gl.TEXTURE_2D,textures.get(mesh.texture));
        gl.uniformMatrix3fv(surface.transform,false,matrix);
        gl.uniform3fv(surface.offset,offset);gl.uniform1f(surface.light,light);
        gl.drawArrays(gl.TRIANGLES,0,mesh.count);
      }
    }
    // Solid texels establish depth. Blend glass and soft edges from the far side afterwards.
    gl.disable(gl.BLEND);meshPass(false);
    batch.sort((a,b)=>a.depth-b.depth);
    gl.enable(gl.BLEND);gl.depthMask(false);meshPass(true);
    if(poses.length||emissions[tick].length)drawOrigins(tick,center,dpr,use);
    gl.depthMask(true);
    gl.disableVertexAttribArray(0);gl.disableVertexAttribArray(1);
  }

  let drag;
  canvas.onpointerdown=e=>{
    if(drag)return;
    drag={id:e.pointerId,x:e.clientX,y:e.clientY,yaw,pitch};
    canvas.setPointerCapture(e.pointerId);canvas.classList.add("drag");
  };
  canvas.onpointermove=e=>{
    if(e.pointerId!==drag?.id)return;
    yaw=drag.yaw-(e.clientX-drag.x)*.009;
    pitch=clamp(drag.pitch+(e.clientY-drag.y)*.009,-1.48,1.48);
    refresh();
  };
  canvas.onlostpointercapture=()=>{drag=null;canvas.classList.remove("drag")};
  function scaleBy(factor){zoom=clamp(zoom*factor,.35,5);refresh()}
  canvas.addEventListener("wheel",e=>{
    if(e.ctrlKey)return;
    e.preventDefault();scaleBy(Math.exp(-e.deltaY*.0015));
  },{passive:false});
  return {best,reset,scaleBy,dispose,
    render(tick){
      draw(tick);
      return {zoom,ready,axes:basis(yaw,pitch),count:frames[tick].length,origins:emissions[tick].length};
    }
  };
}
