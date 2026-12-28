# An independent, small PyTorch version of MiniT2I B/16 mean flow, to have something to compare our C++ against.
import math, torch, torch.nn.functional as F
from safetensors.torch import load_file
D,H,HD=768,12,64
class Net:
    def __init__(s,path):
        s.w={k.removeprefix("model.net."):v.float() for k,v in load_file(path).items()}
    def lin(s,n,x): return F.linear(x,s.w[n+".weight"],s.w.get(n+".bias"))
    def rms(s,n,x): return x*torch.rsqrt(x.pow(2).mean(-1,keepdim=True)+1e-6)*s.w[n+".weight"]
    def mlp(s,n,x): return s.lin(n+".w2",F.silu(s.lin(n+".w1",x))*s.lin(n+".w3",x))
    def temb(s,n,t):
        a=float(t)*torch.exp(-math.log(1e4)*torch.arange(128)/128)
        return s.lin(n+".mlp.2",F.silu(s.lin(n+".mlp.0",torch.cat([a.cos(),a.sin()])[None])))
    def heads(s,n,x): return s.lin(n,x).reshape(x.shape[0],3,H,HD).permute(1,2,0,3)   # 3,H,L,HD
    def step(s,z,h,om,t0,t1,ctx,mask):
        w=s.w; n=int(mask.sum())
        x=F.conv2d(F.conv2d(z,w["img_embedder.proj1.weight"],stride=16),w["img_embedder.proj2.weight"],w["img_embedder.proj2.bias"]).flatten(2)[0].T
        o=1/1e4**(torch.arange(D//4)/(D/4)); g=torch.arange(32.)
        f=lambda p:torch.cat([(p[:,None]*o).sin(),(p[:,None]*o).cos()],1)
        x=x+torch.cat([f(g.repeat(32)),f(g.repeat_interleave(32))],1)
        ctx=ctx*mask[:,None]; txt=s.lin("txt_embedder",ctx); txt[n:]=w["text_mask_embedding"][0,0]
        pooled=ctx.mean(0,keepdim=True)
        aux=torch.cat([w["context_tokens"][0]+s.lin("aux_pooled_embedder",pooled)+(1-n/256)*w["pooled_mask_embedding"],
          w["omega_tokens"][0]+s.temb("omega_embedder",1-1/om),w["t_min_tokens"][0]+s.temb("t_min_embedder",t0),
          w["t_max_tokens"][0]+s.temb("t_max_embedder",t1),w["time_tokens"][0]+s.temb("h_embedder",h)])
        txt=torch.cat([aux,txt]); A=len(aux); L=len(txt)
        def rot(q,a): 
            a=torch.cat([a,a],-1); q1,q2=q.chunk(2,-1); return q*a.cos()+torch.cat([-q2,q1],-1)*a.sin()
        ta=torch.arange(L)[:,None]*(1/1e4**(torch.arange(0,HD,2)/HD))
        fr=1/1e4**(torch.arange(0,32,2)/32); va=torch.cat([g.repeat_interleave(32)[:,None]*fr,g.repeat(32)[:,None]*fr],-1)
        ja=torch.cat([ta,va]).clone(); ja[:A]=0
        att=lambda q,k,v:F.scaled_dot_product_attention(q[None],k[None],v[None])[0].transpose(0,1).reshape(-1,D)
        for i in range(2):
            p=f"txt_preamble_blocks.{i}."; q,k,v=s.heads(p+"qkv",s.rms(p+"norm1",txt))
            txt=txt+s.lin(p+"attn_proj",att(rot(s.rms(p+"q_norm",q),ta),rot(s.rms(p+"k_norm",k),ta),v)); txt=txt+s.mlp(p+"mlp",s.rms(p+"norm2",txt))
        for i in range(17):
            p=f"double_blocks.{i}."; a=s.heads(p+"txt_qkv",s.rms(p+"txt_norm1",txt)); b=s.heads(p+"img_qkv",s.rms(p+"img_norm1",x))
            q,k,v=torch.cat([a,b],2); r=att(rot(s.rms(p+"q_norm",q),ja),rot(s.rms(p+"k_norm",k),ja),v)
            x=x+s.lin(p+"img_attn_proj",r[L:]); txt=txt+s.lin(p+"txt_attn_proj",r[:L])
            x=x+s.mlp(p+"img_mlp",s.rms(p+"img_norm2",x)); txt=txt+s.mlp(p+"txt_mlp",s.rms(p+"txt_norm2",txt))
        o=s.lin("final_layer.linear",s.rms("final_layer.norm_final",x)).reshape(32,32,16,16,3)
        return torch.einsum("hwpqc->chpwq",o).reshape(1,3,512,512)
    def sample(s,ctx,mask,seed,steps=4,om=12.):
        z=torch.randn(1,3,512,512,generator=torch.Generator().manual_seed(seed))*2
        for i in range(steps):
            t=1-i/steps; p=s.step(z,1/steps,om,.2,.8,ctx,mask); z=z-(1/steps)*(z-p)/max(t,.05)
        return z
