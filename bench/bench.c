// CPU time of decoding a clip in software, and of what is done with each picture afterwards.
#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libswscale/swscale.h>
#include <sys/resource.h>
#include <time.h>
#include <string.h>
#include <stdio.h>
#include <stdlib.h>
static double cpu(void){struct rusage r;getrusage(RUSAGE_SELF,&r);return r.ru_utime.tv_sec+r.ru_stime.tv_sec+(r.ru_utime.tv_usec+r.ru_stime.tv_usec)/1e6;}
static double wall(void){struct timespec t;clock_gettime(CLOCK_MONOTONIC,&t);return t.tv_sec+t.tv_nsec/1e9;}
int main(int n,char**a){ // file threads loop(0 all,1 nonref off,2 off) skip(0,1 nonref) fast out(0 none,1 rgba,2 copy planes,3 half-size copy)
  int threads=atoi(a[2]),loop=atoi(a[3]),skip=atoi(a[4]),fast=atoi(a[5]),out=atoi(a[6]);
  av_log_set_level(AV_LOG_ERROR);
  AVFormatContext*f=0; if(avformat_open_input(&f,a[1],0,0))return 1; avformat_find_stream_info(f,0);
  const AVCodec*c=0; int s=av_find_best_stream(f,AVMEDIA_TYPE_VIDEO,-1,-1,0,0);
  c=f->streams[s]->codecpar->codec_id==AV_CODEC_ID_AV1?avcodec_find_decoder_by_name("libdav1d"):avcodec_find_decoder(f->streams[s]->codecpar->codec_id);
  AVCodecContext*d=avcodec_alloc_context3(c); avcodec_parameters_to_context(d,f->streams[s]->codecpar);
  d->thread_count=threads; if(loop)d->skip_loop_filter=loop==1?AVDISCARD_NONREF:AVDISCARD_ALL; if(skip)d->skip_frame=AVDISCARD_NONREF; if(fast)d->flags2|=AV_CODEC_FLAG2_FAST;
  if(avcodec_open2(d,c,0))return 2;
  AVPacket*p=av_packet_alloc(); AVFrame*r=av_frame_alloc(); struct SwsContext*w=0; uint8_t*buf=0; int frames=0; double c0=cpu(),w0=wall(); int packets=0,end=0; unsigned sum=0;
  while(!end){ int e=av_read_frame(f,p); if(e<0){avcodec_send_packet(d,0);end=1;} else if(p->stream_index==s){packets++;avcodec_send_packet(d,p);} av_packet_unref(p);
    while(!avcodec_receive_frame(d,r)){ frames++;
      if(!buf)buf=aligned_alloc(64,(size_t)(r->width+64)*(r->height+64)*4);
      if(out==1){ if(!w)w=sws_getContext(r->width,r->height,r->format,r->width,r->height,AV_PIX_FMT_RGBA,SWS_BILINEAR,0,0,0); uint8_t*dst[4]={buf}; int st[4]={(r->width+63)/64*64*4}; sws_scale(w,(const uint8_t*const*)r->data,r->linesize,0,r->height,dst,st);}
      if(out==2){ int b=(r->format==AV_PIX_FMT_YUV420P)?1:2; uint8_t*o=buf; for(int i=0;i<3;i++){int W=(i?(r->width+1)/2:r->width)*b,H=i?(r->height+1)/2:r->height; for(int y=0;y<H;y++,o+=W)memcpy(o,r->data[i]+y*r->linesize[i],W);} }
      if(buf)sum+=buf[frames]; av_frame_unref(r);} }
  printf("%-14s thr=%d loop=%d skip=%d fast=%d out=%d  packets %4d shown %4d  cpu %6.2f ms/packet  wall %6.2f ms/packet %u\n",strrchr(a[1],'/')+1,threads,loop,skip,fast,out,packets,frames,(cpu()-c0)*1000/packets,(wall()-w0)*1000/packets,sum&1); return 0; }
