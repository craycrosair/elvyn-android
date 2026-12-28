import sys,time,torch,resource,base64,io,json,os
from PIL import Image,ImageDraw
from huggingface_hub import snapshot_download,hf_hub_download
which=sys.argv[1]; P=[l.strip() for l in open("probe/prompts.txt") if l.strip()]
torch.set_grad_enabled(False); torch.set_num_threads(4)
if which=="minit2i":
    from transformers import T5EncoderModel,AutoTokenizer
    sys.path.insert(0,"probe"); from minit2i_torch import Net
    d=snapshot_download("lox9973/MiniT2I-B-16-MF-compact",revision="c7defbaeaace9cf68095b12a0cf046ffc16de3f7",ignore_patterns=["*.py","assets/*"])
    tok=AutoTokenizer.from_pretrained(d+"/tokenizer"); enc=T5EncoderModel.from_pretrained(d+"/text_encoder",dtype=torch.float32)
    net=Net(d+"/transformer/diffusion_pytorch_model.safetensors")
    def gen(p,seed):
        t=tok([p],padding="max_length",max_length=256,return_tensors="pt")
        if seed==0: print("ids",p,t.input_ids[0][:int(t.attention_mask.sum())].tolist())
        z=net.sample(enc(input_ids=t.input_ids,attention_mask=t.attention_mask).last_hidden_state[0],t.attention_mask[0].float(),seed)
        return Image.fromarray((z[0].clamp(-1,1)*127.5+128).clamp(0,255).to(torch.uint8).permute(1,2,0).numpy())
else:
    from diffusers import StableDiffusionPipeline,AutoencoderTiny,DDPMScheduler
    if which=="sdxs":
        pipe=StableDiffusionPipeline.from_pretrained("IDKiro/sdxs-512-dreamshaper",torch_dtype=torch.float32); kw=dict(num_inference_steps=1,guidance_scale=0)
    elif which=="lcm":
        pipe=StableDiffusionPipeline.from_pretrained("SimianLuo/LCM_Dreamshaper_v7",safety_checker=None,torch_dtype=torch.float32,custom_pipeline=None)
        from diffusers import LCMScheduler; pipe.scheduler=LCMScheduler.from_config(pipe.scheduler.config); kw=dict(num_inference_steps=4,guidance_scale=8.0)
        pipe.vae=AutoencoderTiny.from_pretrained("madebyollin/taesd")
    elif which=="nitro":
        pipe=StableDiffusionPipeline.from_pretrained("stabilityai/sd-turbo",torch_dtype=torch.float32)
        f=hf_hub_download("amd/Nitro-1-SD","nitro-1-sd.bin"); pipe.unet.load_state_dict(torch.load(f,map_location="cpu",weights_only=True))
        pipe.scheduler=DDPMScheduler.from_config(pipe.scheduler.config,timestep_spacing="leading"); kw=dict(num_inference_steps=1,guidance_scale=0,timesteps=[999])
        pipe.vae=AutoencoderTiny.from_pretrained("madebyollin/taesd")
    pipe.set_progress_bar_config(disable=True)
    gen=lambda p,seed: pipe(p,height=512,width=512,generator=torch.Generator().manual_seed(seed),**kw).images[0]
S=300; sheet=Image.new("RGB",(4*S,3*S)); ts=[]
for i,p in enumerate(P):
    t=time.time(); im=gen(p,0); ts.append(time.time()-t); sheet.paste(im.resize((S,S),Image.LANCZOS),(i%4*S,i//4*S))
print(which,"seconds",[round(x,1) for x in ts],"peak MB",resource.getrusage(resource.RUSAGE_SELF).ru_maxrss//1024,flush=True)
b=io.BytesIO(); sheet.save(b,"JPEG",quality=82); e=base64.b64encode(b.getvalue()).decode()
print("BEGIN64",which+".jpg"); [print(e[i:i+4000]) for i in range(0,len(e),4000)]; print("END64")
