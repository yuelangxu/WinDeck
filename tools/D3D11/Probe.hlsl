Texture2D<float4> src : register(t0);
float4 VS(uint id:SV_VertexID) : SV_Position {
  return float4(id==2 ? 3.0 : -1.0, id==1 ? 3.0 : -1.0, 0.5, 1);
}
float4 PS(float4 p:SV_Position) : SV_Target {
  return src.Load(int3(uint2(p.xy)/32,0));
}

// The second pass reads the validated 64 x 64 texture. The large tiles retain
// the exact central color from each quadrant and add a shaded edge and shadow.
float tile(float2 p) {
    float2 q=abs(p)-float2(62,62);
    return length(max(q,0.))+min(max(q.x,q.y),0.)-18.;
}
float4 View(float4 pos:SV_Position) : SV_Target {
    float2 uv=pos.xy-float2(232,225);
    float2 p=float2(uv.x*.989949+uv.y*.141421, -uv.x*.141421+uv.y*.989949);
    float3 bg=lerp(float3(.046,.084,.16),float3(.114,.187,.318),saturate(.95-length(uv)/420.));
    float2 grid=abs(frac(uv/21.-.5)-.5)*21.;
    bg+=.17*(1.-smoothstep(.35,.98,length(grid)));
    int2 quadrant=int2(p.x>0,p.y>0);
    float2 local=p-(float2(quadrant)*2.-1.)*88.;
    float3 paint=src.Load(int3(quadrant*32+16,0)).rgb;
    float edge=tile(local);
    float aa=saturate(.5-edge);
    bg*=1.-.52*(1.-smoothstep(-3.,10.,tile(local-float2(0,14))));
    bg=lerp(bg,paint*.47,1.-smoothstep(-.55,.55,tile(local-float2(0,7))));
    float shade=smoothstep(28.,88.,length(local));
    float3 face=paint*(1.-.17*shade*local.y/80.)+.076*shade*(1.-local.y/80.);
    face=lerp(face,1.,.58*(1.-smoothstep(.05,1.45,abs(edge+2.2))));
    return float4(lerp(bg,face,aa),1.);
}
