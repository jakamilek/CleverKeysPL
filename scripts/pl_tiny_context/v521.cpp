// Controlled geometry experiment, not the Android decoder. See V521.md.
#include "geometry_probe.hpp"
#include <fstream>
struct Pair {
    int rank;
    string word;
    Point a,b;
};
vector<Pair> pairs;
vector<string> names;

string hint(const Path& p, int ms) {
    auto first = p.front();
    float x = p.back().x-first.x, y = p.back().y-first.y;
    float length = hypotf(x,y);
    if (length < .70f || length > 3.45f || abs(y) > 3.4f) return {};
    float prev = 0;
    for (auto v : p) {
        float u = v.x-first.x, w = v.y-first.y;
        float along = (u*x+w*y)/length;
        if (along < -.18f || along > length+.18f || along < prev-.26f ||
            abs(u*y-w*x) > .3f*length) return {};
        prev = max(prev,along);
    }
    bool fast = ms>=25 && ms<=400 && length*1000/ms>=12;
    float cost = 1e9f;
    string best;
    for (auto& [i,word,a,b] : pairs) {
        float ax = b.x-a.x, ay = b.y-a.y, span = hypotf(ax,ay);
        if (ax*x+ay*y < .92f*span*length) continue;
        float sx = first.x-a.x, sy = first.y-a.y;
        float start = (sx*ax+sy*ay)/span;
        float end = ((sx+x)*ax+(sy+y)*ay)/span-span;
        if (start < -.36f || start > 1.30f || end < .45f || end > (fast ? 2.25f : 1.38f)) continue;
        float side1 = abs(sx*ay-sy*ax)/span;
        float side2 = abs((sx+x)*ay-(sy+y)*ax)/span;
        if (max(side1,side2) > .45f) continue;
        float score = side1+side2+abs(start)*.45f+end*.25f+i*.001f;
        if (score < cost) { cost = score; best = word; }
    }
    return best;
}

struct Trial { Path trace; string word; };
void evaluate(const vector<Trial>& cases, int mode, int ms) {
    int before=0, offered=0, recovered=0, lost=0, wrong=0, empty=0;
    #pragma omp parallel for reduction(+:before,offered,recovered,lost,wrong,empty) num_threads(6)
    for (int i=0; i<(int)cases.size(); ++i) {
        auto& [p,w] = cases[i];
        auto top = picks(p,0,names.size());
        string candidate = hint(p,ms);
        bool hit=false, shown=false;
        for (auto& e : top) {
            hit |= names[e.second]==w;
            shown |= names[e.second]==candidate;
        }
        before += hit;
        if (candidate.empty() || shown) continue;
        offered++;
        empty += top.empty();
        wrong += candidate!=w;
        recovered += !hit && candidate==w;
        lost += hit && top.size()==3 && names[top.back().second]==w;
    }
    cout<<mode<<' '<<ms<<' '<<before<<' '<<offered<<' '<<recovered<<' '<<lost
        <<' '<<wrong<<' '<<empty<<' '<<before+recovered-lost<<endl;
}

int main(int argc, char** argv) {
    if (argc!=2 || !readWords(names) || names.size()!=205048) return 1;
    ifstream pool(argv[1]);
    int rank;
    string word,keys;
    while (pool>>rank>>word>>keys) {
        Point a=key[(int)keys[0]], b=key[(int)keys[1]];
        float len=distanceOf(a,b);
        if (len>=.75f && len<=1.55f) pairs.push_back({rank,word,a,b});
    }
    if (pairs.empty()) return 1;
    mt19937 gen(521);
    normal_distribution<float> noise(0,.12f);
    for (int mode=0; mode<6; mode++) {
        vector<Trial> cases;
        while (cases.size() < 10000) {
            Path p;
            string target;
            if (mode<4) {
                auto& item=pairs[gen()%pairs.size()];
                target=item.word;
                auto a=item.a, b=item.b;
                float norm=distanceOf(a,b);
                float dx=(b.x-a.x)/norm, dy=(b.y-a.y)/norm;
                int start=mode>=2, end=mode==3 ? 2 : (mode!=0);
                p={{a.x+start*dx,a.y+start*dy},{b.x+end*dx,b.y+end*dy}};
            } else {
                size_t id;
                do { id=gen()%paths.size(); }
                while (paths[id].size()>3 || shapes[id].length>3.45f);
                target=names[id]; p=paths[id];
            }
            if (mode!=4) for (auto& q:p) { q.x+=noise(gen); q.y+=noise(gen); }
            if (any_of(p.begin(), p.end(), [](Point q) {
                return q.x < 0 || q.x > 10 || q.y < -.5f || q.y > 2.5f;
            })) continue;
            if (p.size()==2) p.insert(p.begin()+1, Point{(p[0].x+p[1].x)/2,(p[0].y+p[1].y)/2});
            cases.push_back({p,target});
        }
        evaluate(cases,mode,110);
        if (mode==3 || mode==5) evaluate(cases,mode,350);
    }
}
