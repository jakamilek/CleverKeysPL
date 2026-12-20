// Surrogate for checking horizontal perturbations. See V52.md for limits.
#include <algorithm>
#include <cmath>
#include <iostream>
#include <random>
#include <string>
#include <vector>
using namespace std;

struct Point { float x, y; };
using Path = vector<Point>;
struct Shape { Point v[32]; float length; };
Point key[128];
vector<int> buckets[128][128];
vector<Shape> shapes;
vector<Path> paths;

float distanceOf(Point a, Point b) {
    return hypotf(a.x - b.x, a.y - b.y);
}

Shape samplePath(const Path& a) {
    Shape r;
    vector<float> d{0};
    for (size_t i = 1; i < a.size(); ++i)
        d.push_back(d.back() + distanceOf(a[i], a[i-1]));
    r.length = d.back();
    size_t j = 1;
    for (int i = 0; i < 32; ++i) {
        float u = i * r.length / 31;
        while (j + 1 < a.size() && u > d[j]) ++j;
        float m = (u - d[j-1]) / max(.00001f, d[j] - d[j-1]);
        r.v[i] = {a[j-1].x + m * (a[j].x - a[j-1].x),
                  a[j-1].y + m * (a[j].y - a[j-1].y)};
    }
    return r;
}

float unit(float x) { return clamp(x, 0.f, 1.f); }

Path expandPath(Path v) {
    float lo = 10, hi = 0;
    for (auto p : v) { lo = min(lo,p.x); hi = max(hi,p.x); }
    if (hi-lo <= 5.2f || lo < 1.23f || hi > 8.77f || lo > 2.65f || hi < 7.35f) return v;
    float gain = unit((hi-lo-5.2f)/.8f) * .22f;
    for (auto& p : v) {
        p.x += gain * (unit((p.x-6)/2)*unit((9.3f-hi)/.9f)
                     - unit((4-p.x)/2)*unit((lo-.7f)/.9f));
    }
    return v;
}

vector<int> nearest(Point a) {
    vector<pair<float,int>> d;
    for (int i = 'a'; i <= 'z'; ++i) d.push_back({distanceOf(a,key[i]),i});
    partial_sort(d.begin(), d.begin()+2, d.end());
    return {d[0].second, d[1].second};
}

int position(const Path& a, int id) {
    auto t = samplePath(a);
    vector<pair<float,int>> v;
    for (int x : nearest(a.front())) for (int y : nearest(a.back())) {
        for (int j : buckets[x][y]) {
            float ratio = t.length / shapes[j].length;
            if (ratio >= .55 && ratio <= 1.9) v.emplace_back(abs(logf(ratio)), j);
        }
    }
    if (v.size() > 1200) {
        nth_element(v.begin(), v.begin()+1200, v.end());
        v.resize(1200);
    }
    for (auto& e : v) {
        auto& u = shapes[e.second];
        float sum = 0;
        for (int i = 0; i < 32; ++i) {
            float x = u.v[i].x-t.v[i].x, y = u.v[i].y-t.v[i].y;
            sum += sqrtf(x*x+y*y);
        }
        e.first = 2*sum*sum/1024 + 4*e.first*e.first;
    }
    int k = min(3, (int)v.size());
    partial_sort(v.begin(), v.begin()+k, v.end());
    for (int i = 0; i < k; ++i) if (v[i].second == id) return i+1;
    return 4;
}

int main() {
    int y = 0;
    for (string row : {"qwertyuiop","asdfghjkl","zxcvbnm"}) {
        float x = .5 + y*.5;
        for (unsigned char c : row) key[c] = {x++, (float)y};
        ++y;
    }
    string s, word;
    while (cin >> s >> word) {
        Path a;
        for (unsigned char c : s) {
            if (c < 'a' || c > 'z') return 1;
            if (a.empty() || distanceOf(a.back(), key[c]) > 0) a.push_back(key[c]);
        }
        if (a.size() < 2) return 1;
        buckets[(int)s.front()][(int)s.back()].push_back(shapes.size());
        shapes.push_back(samplePath(a));
        paths.push_back(a);
    }
    if (paths.size() != 205048) return 1;
    mt19937 gen(5299);
    normal_distribution<float> noise(0,.15);
    for (int mode = 0; mode < 3; ++mode) {
        vector<pair<Path,int>> cases;
        while (cases.size() < 10000) {
            int k = gen() % paths.size();
            auto a = paths[k];
            float lo = 10, hi = 0;
            for (auto p : a) { lo = min(lo,p.x); hi = max(hi,p.x); }
            if (hi-lo < (mode == 2 ? 7.2 : 5.2)) continue;
            for (auto& p : a) {
                if (mode == 2) p.x += .85f*(unit((3-p.x)/2)-unit((p.x-7)/2));
                if (mode) { p.x += noise(gen); p.y += noise(gen); }
            }
            cases.push_back({a,k});
        }
        int one=0, three=0, old1=0, old3=0, win=0, loss=0, active=0;
        #pragma omp parallel for reduction(+:one,three,old1,old3,win,loss,active) num_threads(6)
        for (int i = 0; i < (int)cases.size(); ++i) {
            const auto& [a,id] = cases[i];
            auto b = expandPath(a);
            int p = position(a,id), r = position(b,id);
            old1 += p==1; old3 += p<=3;
            one += r==1; three += r<=3;
            win += p>3 && r<=3;
            loss += p<=3 && r>3;
            for (size_t u = 0; u < b.size(); ++u) {
                if (b[u].x != a[u].x) { ++active; break; }
            }
        }
        cout << mode << ' ' << old1 << ' ' << one << ' ' << old3 << ' ' << three
             << ' ' << win << ' ' << loss << ' ' << active << endl;
    }
}
