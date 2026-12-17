"use strict";
// The caller owns the replay clock. Every render reads a complete pose snapshot.
function createStudioView(canvas, scene, refresh, fallback) {
  const gl=canvas.getContext("webgl2",{alpha:false,antialias:true,powerPreference:"low-power"});
  if(!gl)throw new Error("当前浏览器无法使用 WebGL 2");
  const {assets,frames}=scene;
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
    vec4 project(vec3 offset){
      vec3 p=offset*view;
      float depth=distanceToCenter-p.z;
      // Near and far planes scale with the orbit distance.
      return vec4(p.xy*lens,depth*1.001-distanceToCenter*.01,depth);
    }`;
  let grid,mark,surface;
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
        vec3 ray=view*vec3(uv/lens,-1.);
        float t=(eye.y-floorY)/(max(-ray.y,.0001));
        vec2 pos=(eye.xz+t*ray.xz)/spacing;
        float intensity=.065*lines(pos*4.)+.155*lines(pos);
        float fade=smoothstep(.01,.23,-ray.y)*(1.-smoothstep(6.,42.,t/spacing));
        vec3 base=mix(vec3(.029,.061,.105),vec3(.078,.155,.222),
                      exp(-1.5*dot(uv,uv)));
        color=vec4(base+fade*(vec3(.009,.018,.028)+vec3(.38,.64,.82)*intensity),1.);
      }`, "view eye lens floorY spacing");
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
      }`, "view lens distanceToCenter anchor size");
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
        vec3 tint=mix(diffuse*.72,vec3(.86)+diffuse*.16,light);
        color=vec4(pixel.rgb*tint,pixel.a);
      }`, "view lens distanceToCenter transform offset light transparent");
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
    for(const [id,meshes] of Object.entries(assets.models))models.set(id,meshes.map(geometry));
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
      if(!poses.length){view=null;continue}
      if(!view)view={lo:[Infinity,Infinity,Infinity],hi:[-Infinity,-Infinity,-Infinity],ground:Infinity};
      views[t]=view;
      let scale=0,count=0;
      for(const p of poses){
        const meshes=models.get(p.model);
        if(!meshes?.length)throw new Error("缺少模型 "+p.model);
        const axes=transform(p);
        view.ground=Math.min(view.ground,p.anchor[1]);
        let size=0;
        for(const mesh of meshes){
          const center=add(p.position,rotate(axes,mesh.center));
          for(let i=0;i<3;i++){
            const r=mesh.half.reduce((sum,v,j)=>sum+Math.abs(axes[j][i])*v,0);
            view.lo[i]=Math.min(view.lo[i],center[i]-r);
            view.hi[i]=Math.max(view.hi[i],center[i]+r);
            size=Math.max(size,r);
          }
        }
        if(size>.0001){scale+=size;count++}
      }
      if(!count)continue;
      // Prefer many active entities at full scale rather than the first tiny spawn frame.
      const rank=count+scale/(scale+1);
      if(rank>score){best=t;score=rank}
    }
    return {best,views};
  }

  let analysis;
  try{load();analysis=analyze()}catch(error){dispose();throw error}
  const {best,views}=analysis;
  function draw(tick){
    const poses=frames[tick];
    const cameraFrame=views[tick]??views[best];
    if(!cameraFrame||disposed)return;
    const {lo,hi,ground}=cameraFrame;
    const center=mul(add(lo,hi),.5);
    const half=mul(sub(hi,lo),.5);
    const size=Math.max(.1,...half);
    const dpr=Math.min(devicePixelRatio||1,2);
    const w=Math.max(1,Math.round(canvas.clientWidth*dpr)),h=Math.max(1,Math.round(canvas.clientHeight*dpr));
    if(canvas.width!==w||canvas.height!==h){canvas.width=w;canvas.height=h}
    gl.viewport(0,0,w,h);
    const view=basis(yaw,pitch),[right,up,back]=view;
    const lens=[2.4*h/w,2.4];
    const extent=axis=>dot(half,axis.map(Math.abs));
    const distance=(Math.max(extent(right)*lens[0]*1.18,extent(up)*lens[1]*1.32,size*.75)+extent(back)*.6)/zoom;
    const eye=add(center,mul(back,distance));
    const matrix=view.flat();
    function use(shader){
      gl.useProgram(shader.program);
      gl.uniformMatrix3fv(shader.view,false,matrix);
      gl.uniform2fv(shader.lens,lens);
      if(shader.distanceToCenter)gl.uniform1f(shader.distanceToCenter,distance);
    }
    gl.depthMask(true);
    gl.clear(gl.DEPTH_BUFFER_BIT);
    gl.disable(gl.DEPTH_TEST);
    gl.disable(gl.BLEND);
    use(grid);
    gl.uniform3fv(grid.eye,eye);
    gl.uniform1f(grid.floorY,ground);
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
      for(const mesh of models.get(p.model)){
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
      return {zoom,ready,axes:basis(yaw,pitch),count:frames[tick].length};
    }
  };
}
