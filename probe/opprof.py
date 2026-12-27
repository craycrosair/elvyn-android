import sys,re
p=sys.argv[1]; s=open(p).read()
# time per op on thread 0, barrier included
i=s.index("static thread_ret_t ggml_graph_compute_thread(")
body=s[i:]
m=re.search(r"ggml_compute_forward\(&params, node\);",body)
assert m, "no call"
body=body[:m.start()]+"{ int64_t t0_=ggml_time_us(); ggml_compute_forward(&params, node); if(params.ith==0){ int k_=node->op==GGML_OP_MUL_MAT && node->src[0]->type<=1 ? GGML_OP_COUNT : node->op; opp_t[k_]+=ggml_time_us()-t0_; opp_n[k_]++; } }"+body[m.end():]
# barrier after the node
b=re.search(r"ggml_barrier\(state->threadpool\);",body[m.start():])
if b:
    k=m.start()+b.start(); l=m.start()+b.end()
    body=body[:k]+"{ int64_t t0_=ggml_time_us(); ggml_barrier(state->threadpool); if(params.ith==0){ opp_t[0]+=ggml_time_us()-t0_; opp_n[0]++; } }"+body[l:]
s=s[:i]+'''static int64_t opp_t[GGML_OP_COUNT+1], opp_n[GGML_OP_COUNT+1];
__attribute__((destructor)) static void opp_print(void){ for(int i=0;i<=GGML_OP_COUNT;i++) if(opp_n[i]) fprintf(stderr,"OPPROF %-24s n=%lld ms=%.1f\\n", i==GGML_OP_COUNT?"MUL_MAT_float":i?ggml_op_name((enum ggml_op)i):"BARRIER",(long long)opp_n[i],opp_t[i]/1000.0); }
'''+body
open(p,'w').write(s)
