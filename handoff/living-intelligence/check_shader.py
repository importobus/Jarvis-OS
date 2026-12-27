import ctypes as C, os, pathlib, hashlib
os.environ.setdefault('EGL_PLATFORM','surfaceless')
os.environ.setdefault('LIBGL_ALWAYS_SOFTWARE','1')
E=C.CDLL('libEGL.so.1'); G=C.CDLL('libGLESv2.so.2')
I=C.c_int; U=C.c_uint; P=C.c_void_p; F=C.c_float
def fn(lib,n,ret,*args):
 f=getattr(lib,n);f.restype=ret;f.argtypes=list(args);return f
display=fn(E,'eglGetDisplay',P,P)(None)
major=I();minor=I(); assert fn(E,'eglInitialize',U,P,C.POINTER(I),C.POINTER(I))(display,C.byref(major),C.byref(minor))
assert fn(E,'eglBindAPI',U,U)(0x30A0)
attrs=(I*13)(0x3024,8,0x3023,8,0x3022,8,0x3021,8,0x3033,1,0x3040,0x40,0x3038)
cfg=P();num=I()
assert fn(E,'eglChooseConfig',U,P,C.POINTER(I),C.POINTER(P),I,C.POINTER(I))(display,attrs,C.byref(cfg),1,C.byref(num)) and num.value
surface=fn(E,'eglCreatePbufferSurface',P,P,P,C.POINTER(I))(display,cfg,(I*5)(0x3057,160,0x3056,160,0x3038))
context=fn(E,'eglCreateContext',P,P,P,P,C.POINTER(I))(display,cfg,None,(I*3)(0x3098,3,0x3038))
assert surface and context and fn(E,'eglMakeCurrent',U,P,P,P,P)(display,surface,surface,context)
print('GL:',fn(G,'glGetString',C.c_char_p,U)(0x1F02).decode())
p=pathlib.Path(__file__).resolve().parents[2] / 'app/src/main/res/raw'
def compile_shader(file,kind):
 code=file.read_bytes(); src=C.c_char_p(code); size=I(len(code))
 sh=fn(G,'glCreateShader',U,U)(kind)
 fn(G,'glShaderSource',None,U,I,C.POINTER(C.c_char_p),C.POINTER(I))(sh,1,C.byref(src),C.byref(size))
 fn(G,'glCompileShader',None,U)(sh);ok=I()
 fn(G,'glGetShaderiv',None,U,U,C.POINTER(I))(sh,0x8B81,C.byref(ok))
 if not ok.value:
  buf=C.create_string_buffer(8192);fn(G,'glGetShaderInfoLog',None,U,I,P,P)(sh,8192,None,buf);raise RuntimeError(buf.value.decode())
 return sh
def render(frag,visible):
 v=compile_shader(p/'cp07_vert.glsl',0x8B31); f=compile_shader(p/frag,0x8B30)
 prog=fn(G,'glCreateProgram',U)()
 for s in [v,f]:fn(G,'glAttachShader',None,U,U)(prog,s)
 fn(G,'glLinkProgram',None,U)(prog);ok=I()
 fn(G,'glGetProgramiv',None,U,U,C.POINTER(I))(prog,0x8B82,C.byref(ok));assert ok.value
 fn(G,'glUseProgram',None,U)(prog)
 get=fn(G,'glGetUniformLocation',I,U,C.c_char_p)
 def uni(n,*vals):
  loc=get(prog,n.encode())
  if loc>=0: fn(G,'glUniform%df'%len(vals),None,I,*[F]*len(vals))(loc,*vals)
 for n,vals in {'u_res':(160,160),'u_time':(1,), 'u_pRad':(.74,), 'u_pillSize':(.78,.72), 'u_pillBlend':(0,), 'u_haloMult':(.85,), 'u_neck':(.001,), 'u_glyphFlip':(1,), 'u_eyePose':(1,1,0,0),'u_eyeStyle':(0,0,0,visible)}.items():uni(n,*vals)
 vao=U();buf=U()
 fn(G,'glGenVertexArrays',None,I,C.POINTER(U))(1,C.byref(vao));fn(G,'glBindVertexArray',None,U)(vao)
 fn(G,'glGenBuffers',None,I,C.POINTER(U))(1,C.byref(buf));fn(G,'glBindBuffer',None,U,U)(0x8892,buf)
 vertices=(F*8)(-1,-1,1,-1,-1,1,1,1)
 fn(G,'glBufferData',None,U,C.c_ssize_t,P,U)(0x8892,C.sizeof(vertices),vertices,0x88E4)
 loc=fn(G,'glGetAttribLocation',I,U,C.c_char_p)(prog,b'a_pos')
 fn(G,'glEnableVertexAttribArray',None,U)(loc);fn(G,'glVertexAttribPointer',None,U,I,U,C.c_ubyte,I,P)(loc,2,0x1406,0,0,None)
 fn(G,'glViewport',None,I,I,I,I)(0,0,160,160)
 fn(G,'glClearColor',None,F,F,F,F)(0,0,0,0);fn(G,'glClear',None,U)(0x4000)
 fn(G,'glDrawArrays',None,U,I,I)(5,0,4)
 pixels=(C.c_ubyte*(160*160*4))();fn(G,'glReadPixels',None,I,I,I,I,U,U,P)(0,0,160,160,0x1908,0x1401,pixels)
 assert fn(G,'glGetError',U)()==0
 return bytes(pixels)
original=render('cp07_frag.glsl',0); invisible=render('cp07_living_frag.glsl',0); eyes=render('cp07_living_frag.glsl',1)
assert original==invisible,'Base image changed with eyes off'
changed=sum(original[i:i+4]!=eyes[i:i+4] for i in range(0,len(original),4))
assert changed>0 and changed<160*160//4, changed
assert original[3::4]==eyes[3::4], 'Eye layer changed alpha/topology'
print('PASS original and living shader compile/link/render; eyes off pixel-identical; eyes on changed',changed,'pixels; alpha identical.')
