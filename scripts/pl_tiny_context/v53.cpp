// Phone-style gates on top of the simplified geometry_probe.hpp decoder.
// The first 52,973 extra paths can be sampled. Ambiguous ones only veto.
#include "geometry_probe.hpp"
#include <chrono>
#include <limits>
using namespace std::chrono;
constexpr int baseSize = 205048;
constexpr int uniqueCount = 52973;
vector<string> names;
vector<int> groups[128][128];

struct Result {
    int id = -1;
    int scored = 0;
    bool capped = false;
};

Result match(const Path& trace, const Candidates& original) {
    auto t = samplePath(trace);
    Result result;
    if (t.length < 2.5f || t.length > 140.f) return result;
    float best = .45f, runner = numeric_limits<float>::infinity();
    if (!original.empty()) best = min(best,original[0].first-.20f);
    if (best <= 0) return result;
    int winner = -1;
    for (int a:nearest(trace.front())) for (int b:nearest(trace.back())) {
        const auto& group = groups[a][b];
        auto it = lower_bound(group.begin(),group.end(),t.length*.70f,
                [](int id,float len){return shapes[id].length<len;});
        for (;it!=group.end();++it) {
            int id=*it;
            auto& target=shapes[id];
            if (target.length>t.length*1.43f) break;
            float z=logf(t.length/target.length);
            float penalty=4*z*z;
            if (penalty>best+.05f) continue;
            if (++result.scored>1200) { result.capped=true; return result; }
            float bound=32*sqrtf((best+.05f-penalty)*.5f);
            float sum=0;
            for (int i=0;i<32;++i) {
                float dx=t.v[i].x-target.v[i].x, dy=t.v[i].y-target.v[i].y;
                sum+=sqrtf(dx*dx+dy*dy);
                if (sum>bound) break;
            }
            if (sum>bound) continue;
            float cost=penalty+2*sum*sum/1024;
            if (cost<best) {
                if (winner>=0 && names[winner]!=names[id]) runner=min(runner,best);
                winner=id; best=cost;
            } else if (winner<0 || names[winner]!=names[id]) runner=min(runner,cost);
        }
    }
    if (winner>=0 && names[winner]!="-" && runner-best>=.05f) result.id=winner;
    return result;
}

bool present(const Candidates& top, int id) {
    for (auto hit:top) if (names[hit.second]==names[id]) return true;
    return false;
}

void simulate(int count, unsigned seed, float sigma) {
    mt19937 gen(seed);
    normal_distribution<float> noise(0,sigma);
    for (int mode=0;mode<2;++mode) {
        vector<pair<int,Path>> cases;
        while ((int)cases.size()<count) {
            int id=mode?baseSize+gen()%uniqueCount:gen()%baseSize;
            auto p=paths[id];
            if (p.size()<4) continue;
            for (auto& t:p) {t.x+=noise(gen); t.y+=noise(gen);}
            cases.emplace_back(id,p);
        }
        int saved=0,lost=0,changes=0,before=0,capped=0;
        vector<int> comparisons(count);
        vector<double> micros(count);
        for (int i=0;i<count;++i) {
            const auto& [id,p]=cases[i];
            auto original=picks(p,0,baseSize);
            bool ok=present(original,id);
            before+=ok;
            auto start=steady_clock::now();
            auto extra=match(p,original);
            micros[i]=duration<double,micro>(steady_clock::now()-start).count();
            comparisons[i]=extra.scored;
            capped+=extra.capped;
            if (extra.id<0 || present(original,extra.id)) continue;
            changes++;
            saved+=!ok && names[extra.id]==names[id];
            lost+=ok && original.size()==3 && names[original.back().second]==names[id];
        }
        sort(comparisons.begin(),comparisons.end());
        sort(micros.begin(),micros.end());
        cout<<"n "<<count<<" sigma "<<sigma<<" mode "<<mode<<" before "<<before
            <<" offers "<<changes<<" saved "<<saved<<" lost "<<lost<<" after "<<before+saved-lost
            <<" capped "<<capped<<" p95 comparisons "<<comparisons[count*95/100]
            <<" p50/p95 us "<<micros[count/2]<<" "<<micros[count*95/100]<<endl;
    }
}

int main(int argc,char** argv) {
    if (!readWords(names) || (int)paths.size()!=baseSize+55154) return 1;
    for (int a='a';a<='z';++a) for (int b='a';b<='z';++b) {
        auto& g=groups[a][b];
        for (int id:buckets[a][b]) if (id>=baseSize) {
            g.push_back(id);
            for (auto& p:shapes[id].v) {
                p.x=roundf(p.x*16)/16;
                p.y=roundf(p.y*16)/16;
            }
        }
        stable_sort(g.begin(),g.end(),[](int a,int b){return shapes[a].length<shapes[b].length;});
    }
    if (argc==1) {
        simulate(10000,540,.15f);
        simulate(20000,54321,.25f);
        return 0;
    }
    for (int i=1;i<argc;++i) {
        Path p;
        for (unsigned char c:string(argv[i])) {
            if (c<'a' || c>'z') return 1;
            p.push_back(key[c]);
        }
        if (p.size()<2) return 1;
        auto normal=picks(p,0,baseSize);
        auto result=match(p,normal);
        cout<<argv[i]<<" :";
        for(auto hit:normal) cout<<" "<<names[hit.second];
        cout<<" | "<<(result.id<0?"-":names[result.id])<<endl;
    }
}
