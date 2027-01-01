#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

#include "net.h"

namespace {

struct Options {
    std::string param_path;
    std::string bin_path;
    std::string input_blob = "in0";
    std::string output_blob = "out0";
    int width = 640;
    int height = 384;
    int frame_width = 640;
    int frame_height = 360;
    int threads = 2;
    int target_class = 0;
    int pad_value = 114;
    int max_detections = 20;
    float conf_threshold = 0.25f;
    float iou_threshold = 0.45f;
    bool fp16 = true;
    bool self_test = false;
};

struct Anchor {
    float cx;
    float cy;
    float stride;
};

struct Detection {
    float x0;
    float y0;
    float x1;
    float y1;
    float score;
    int cls;
    int top_cls;
};

float sigmoid(float x) {
    if (x >= 0.0f) {
        float z = std::exp(-x);
        return 1.0f / (1.0f + z);
    }
    float z = std::exp(x);
    return z / (1.0f + z);
}

float logit(float p) {
    float c = std::clamp(p, 1e-6f, 1.0f - 1e-6f);
    return std::log(c / (1.0f - c));
}

std::string json_escape(const std::string& s) {
    std::string out;
    out.reserve(s.size() + 8);
    for (unsigned char c : s) {
        switch (c) {
            case '"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\b': out += "\\b"; break;
            case '\f': out += "\\f"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (c < 0x20) {
                    char buf[8];
                    std::snprintf(buf, sizeof(buf), "\\u%04x", c);
                    out += buf;
                } else {
                    out += static_cast<char>(c);
                }
        }
    }
    return out;
}

void log_error_json(const std::string& msg) {
    std::fprintf(stderr, "{\"type\":\"error\",\"message\":\"%s\"}\n", json_escape(msg).c_str());
    std::fflush(stderr);
}

bool parse_int(const char* s, int& out) {
    char* end = nullptr;
    long v = std::strtol(s, &end, 10);
    if (!s || *s == '\0' || (end && *end != '\0')) return false;
    out = static_cast<int>(v);
    return true;
}

bool parse_float(const char* s, float& out) {
    char* end = nullptr;
    float v = std::strtof(s, &end);
    if (!s || *s == '\0' || (end && *end != '\0') || !std::isfinite(v)) return false;
    out = v;
    return true;
}

void print_usage() {
    std::fprintf(stderr,
        "Usage: iris-detector --param FILE --bin FILE [options]\n"
        "Options:\n"
        "  --width INT          Model input width, multiple of 32 (default: 640)\n"
        "  --height INT         Model input height, multiple of 32 (default: 384)\n"
        "  --frame-width INT    Raw RGB24 frame width on stdin (default: 640)\n"
        "  --frame-height INT   Raw RGB24 frame height on stdin (default: 360)\n"
        "  --threads INT        NCNN worker threads (default: 2)\n"
        "  --conf FLOAT         Minimum score to emit (default: 0.25)\n"
        "  --iou FLOAT          NMS IoU threshold (default: 0.45)\n"
        "  --class INT          Target COCO class id (default: 0 = person)\n"
        "  --fp16 0|1           Enable FP16 compute/storage (default: 1)\n"
        "  --pad INT            Letterbox pad value 0..255 (default: 114)\n"
        "  --max-detections INT Max detections per frame (default: 20)\n"
        "  --input-blob NAME    Input blob name (default: in0)\n"
        "  --output-blob NAME   Output blob name (default: out0)\n"
        "  --self-test          Validate model load/output shape and exit\n"
    );
}

bool parse_args(int argc, char** argv, Options& opt) {
    for (int i = 1; i < argc; ++i) {
        std::string a = argv[i];
        auto need_val = [&](const char* name) -> const char* {
            if (i + 1 >= argc) {
                log_error_json(std::string("Missing value for ") + name);
                return nullptr;
            }
            return argv[++i];
        };
        if (a == "--param") {
            const char* v = need_val("--param"); if (!v) return false; opt.param_path = v;
        } else if (a == "--bin") {
            const char* v = need_val("--bin"); if (!v) return false; opt.bin_path = v;
        } else if (a == "--input-blob") {
            const char* v = need_val("--input-blob"); if (!v) return false; opt.input_blob = v;
        } else if (a == "--output-blob") {
            const char* v = need_val("--output-blob"); if (!v) return false; opt.output_blob = v;
        } else if (a == "--width") {
            const char* v = need_val("--width"); if (!v || !parse_int(v, opt.width)) return false;
        } else if (a == "--height") {
            const char* v = need_val("--height"); if (!v || !parse_int(v, opt.height)) return false;
        } else if (a == "--frame-width") {
            const char* v = need_val("--frame-width"); if (!v || !parse_int(v, opt.frame_width)) return false;
        } else if (a == "--frame-height") {
            const char* v = need_val("--frame-height"); if (!v || !parse_int(v, opt.frame_height)) return false;
        } else if (a == "--threads") {
            const char* v = need_val("--threads"); if (!v || !parse_int(v, opt.threads)) return false;
        } else if (a == "--class") {
            const char* v = need_val("--class"); if (!v || !parse_int(v, opt.target_class)) return false;
        } else if (a == "--pad") {
            const char* v = need_val("--pad"); if (!v || !parse_int(v, opt.pad_value)) return false;
        } else if (a == "--max-detections") {
            const char* v = need_val("--max-detections"); if (!v || !parse_int(v, opt.max_detections)) return false;
        } else if (a == "--conf") {
            const char* v = need_val("--conf"); if (!v || !parse_float(v, opt.conf_threshold)) return false;
        } else if (a == "--iou") {
            const char* v = need_val("--iou"); if (!v || !parse_float(v, opt.iou_threshold)) return false;
        } else if (a == "--fp16") {
            int f = 1;
            const char* v = need_val("--fp16"); if (!v || !parse_int(v, f)) return false;
            opt.fp16 = (f != 0);
        } else if (a == "--self-test") {
            opt.self_test = true;
        } else if (a == "--help" || a == "-h") {
            print_usage();
            std::exit(0);
        } else {
            log_error_json("Unknown argument: " + a);
            return false;
        }
    }

    if (opt.param_path.empty() || opt.bin_path.empty()) {
        log_error_json("Both --param and --bin are required");
        return false;
    }
    if (opt.width < 32 || opt.width > 1920 || (opt.width % 32) != 0 ||
        opt.height < 32 || opt.height > 1920 || (opt.height % 32) != 0) {
        log_error_json("Model width and height must be multiples of 32 in [32, 1920]");
        return false;
    }
    if (opt.frame_width < 16 || opt.frame_height < 16 || opt.frame_width > 4096 || opt.frame_height > 4096) {
        log_error_json("Frame width and height must be in [16, 4096]");
        return false;
    }
    if (opt.threads < 1 || opt.threads > 16) {
        log_error_json("Threads must be in [1, 16]");
        return false;
    }
    if (opt.conf_threshold <= 0.0f || opt.conf_threshold >= 1.0f) {
        log_error_json("Confidence threshold must be strictly between 0 and 1");
        return false;
    }
    if (opt.iou_threshold <= 0.0f || opt.iou_threshold > 1.0f) {
        log_error_json("IoU threshold must be in (0, 1]");
        return false;
    }
    if (opt.target_class < 0) {
        log_error_json("Class id must be >= 0");
        return false;
    }
    if (opt.pad_value < 0 || opt.pad_value > 255) {
        log_error_json("Pad value must be in [0, 255]");
        return false;
    }
    if (opt.max_detections < 1 || opt.max_detections > 200) {
        log_error_json("max-detections must be in [1, 200]");
        return false;
    }
    return true;
}

std::vector<Anchor> build_anchors(int w, int h) {
    constexpr int kStrides[3] = {8, 16, 32};
    std::vector<Anchor> anchors;
    for (int s : kStrides) {
        int nx = w / s;
        int ny = h / s;
        anchors.reserve(anchors.size() + static_cast<size_t>(nx * ny));
        for (int y = 0; y < ny; ++y) {
            float cy = (static_cast<float>(y) + 0.5f) * static_cast<float>(s);
            for (int x = 0; x < nx; ++x) {
                float cx = (static_cast<float>(x) + 0.5f) * static_cast<float>(s);
                anchors.push_back(Anchor{cx, cy, static_cast<float>(s)});
            }
        }
    }
    return anchors;
}

std::vector<Detection> decode_and_nms(
    const ncnn::Mat& pred,
    const std::vector<Anchor>& anchors,
    const Options& opt,
    int pad_left,
    int pad_top,
    int scaled_w,
    int scaled_h
) {
    constexpr int kRegMax = 16;
    constexpr int kDflChannels = kRegMax * 4;
    const int num_classes = pred.w - kDflChannels;
    const float min_logit = logit(opt.conf_threshold);
    const float inv_scaled_w = 1.0f / static_cast<float>(scaled_w);
    const float inv_scaled_h = 1.0f / static_cast<float>(scaled_h);

    std::vector<Detection> candidates;
    for (int i = 0; i < pred.h; ++i) {
        const float* row = pred.row(i);
        const float cls_logit = row[kDflChannels + opt.target_class];
        if (cls_logit < min_logit) continue;

        float score = sigmoid(cls_logit);
        int top_cls = opt.target_class;
        float top_logit = cls_logit;
        for (int c = 0; c < num_classes; ++c) {
            float l = row[kDflChannels + c];
            if (l > top_logit) {
                top_logit = l;
                top_cls = c;
            }
        }

        // Distribution Focal Loss (DFL) expectation over 16 bins for left/top/right/bottom.
        float ltrb[4];
        for (int side = 0; side < 4; ++side) {
            const float* bins = row + side * kRegMax;
            float max_v = bins[0];
            for (int b = 1; b < kRegMax; ++b) {
                if (bins[b] > max_v) max_v = bins[b];
            }
            float sum_exp = 0.0f;
            float weighted = 0.0f;
            for (int b = 0; b < kRegMax; ++b) {
                float e = std::exp(bins[b] - max_v);
                sum_exp += e;
                weighted += e * static_cast<float>(b);
            }
            ltrb[side] = (weighted / sum_exp) * anchors[i].stride;
        }

        float x0 = std::clamp((anchors[i].cx - ltrb[0] - static_cast<float>(pad_left)) * inv_scaled_w, 0.0f, 1.0f);
        float y0 = std::clamp((anchors[i].cy - ltrb[1] - static_cast<float>(pad_top)) * inv_scaled_h, 0.0f, 1.0f);
        float x1 = std::clamp((anchors[i].cx + ltrb[2] - static_cast<float>(pad_left)) * inv_scaled_w, 0.0f, 1.0f);
        float y1 = std::clamp((anchors[i].cy + ltrb[3] - static_cast<float>(pad_top)) * inv_scaled_h, 0.0f, 1.0f);
        if (x1 <= x0 || y1 <= y0) continue;

        candidates.push_back(Detection{x0, y0, x1, y1, score, opt.target_class, top_cls});
    }

    std::sort(candidates.begin(), candidates.end(), [](const Detection& a, const Detection& b) {
        return a.score > b.score;
    });

    std::vector<Detection> kept;
    kept.reserve(std::min<size_t>(candidates.size(), static_cast<size_t>(opt.max_detections)));
    std::vector<float> areas;
    areas.reserve(kept.capacity());

    for (const Detection& d : candidates) {
        float area_d = (d.x1 - d.x0) * (d.y1 - d.y0);
        bool suppressed = false;
        for (size_t k = 0; k < kept.size(); ++k) {
            const Detection& m = kept[k];
            float xx0 = std::max(d.x0, m.x0);
            float yy0 = std::max(d.y0, m.y0);
            float xx1 = std::min(d.x1, m.x1);
            float yy1 = std::min(d.y1, m.y1);
            float iw = std::max(0.0f, xx1 - xx0);
            float ih = std::max(0.0f, yy1 - yy0);
            float inter = iw * ih;
            float denom = std::max(area_d + areas[k] - inter, 1e-6f);
            if (inter / denom > opt.iou_threshold) {
                suppressed = true;
                break;
            }
        }
        if (!suppressed) {
            kept.push_back(d);
            areas.push_back(area_d);
            if (static_cast<int>(kept.size()) >= opt.max_detections) break;
        }
    }
    return kept;
}

bool read_exact(FILE* fp, uint8_t* buf, size_t n) {
    size_t offset = 0;
    while (offset < n) {
        size_t got = std::fread(buf + offset, 1, n - offset, fp);
        if (got == 0) return false;
        offset += got;
    }
    return true;
}

ncnn::Mat prepare_input(
    const uint8_t* rgb,
    const Options& opt,
    int scaled_w,
    int scaled_h,
    int pad_left,
    int pad_right,
    int pad_top,
    int pad_bottom
) {
    ncnn::Mat mat;
    if (scaled_w == opt.frame_width && scaled_h == opt.frame_height) {
        mat = ncnn::Mat::from_pixels(rgb, ncnn::Mat::PIXEL_RGB, opt.frame_width, opt.frame_height);
    } else {
        mat = ncnn::Mat::from_pixels_resize(
            rgb, ncnn::Mat::PIXEL_RGB, opt.frame_width, opt.frame_height, scaled_w, scaled_h
        );
    }
    if (pad_left > 0 || pad_right > 0 || pad_top > 0 || pad_bottom > 0) {
        ncnn::Mat padded;
        ncnn::copy_make_border(
            mat, padded, pad_top, pad_bottom, pad_left, pad_right,
            ncnn::BORDER_CONSTANT, static_cast<float>(opt.pad_value)
        );
        mat = padded;
    }
    const float norm_vals[3] = {1.0f / 255.0f, 1.0f / 255.0f, 1.0f / 255.0f};
    mat.substract_mean_normalize(nullptr, norm_vals);
    return mat;
}

bool run_inference(ncnn::Net& net, const Options& opt, const ncnn::Mat& in, ncnn::Mat& out, double& infer_ms) {
    auto t0 = std::chrono::steady_clock::now();
    ncnn::Extractor ex = net.create_extractor();
    if (ex.input(opt.input_blob.c_str(), in) != 0) {
        log_error_json("Failed to set input blob: " + opt.input_blob);
        return false;
    }
    if (ex.extract(opt.output_blob.c_str(), out) != 0) {
        log_error_json("Failed to extract output blob: " + opt.output_blob);
        return false;
    }
    auto t1 = std::chrono::steady_clock::now();
    infer_ms = std::chrono::duration<double, std::milli>(t1 - t0).count();
    return true;
}

}  // namespace

int main(int argc, char** argv) {
    Options opt;
    if (!parse_args(argc, argv, opt)) {
        return 2;
    }

    ncnn::Net net;
    net.opt.use_vulkan_compute = false;
    net.opt.lightmode = true;
    net.opt.num_threads = opt.threads;
    net.opt.use_fp16_packed = opt.fp16;
    net.opt.use_fp16_storage = opt.fp16;
    net.opt.use_fp16_arithmetic = opt.fp16;

    if (net.load_param(opt.param_path.c_str()) != 0) {
        log_error_json("Failed to load param: " + opt.param_path);
        return 3;
    }
    if (net.load_model(opt.bin_path.c_str()) != 0) {
        log_error_json("Failed to load model bin: " + opt.bin_path);
        return 3;
    }

    const std::vector<Anchor> anchors = build_anchors(opt.width, opt.height);
    const float scale = std::min(
        static_cast<float>(opt.width) / static_cast<float>(opt.frame_width),
        static_cast<float>(opt.height) / static_cast<float>(opt.frame_height)
    );
    const int scaled_w = std::clamp(static_cast<int>(std::lround(opt.frame_width * scale)), 1, opt.width);
    const int scaled_h = std::clamp(static_cast<int>(std::lround(opt.frame_height * scale)), 1, opt.height);
    const int pad_left = (opt.width - scaled_w) / 2;
    const int pad_right = opt.width - scaled_w - pad_left;
    const int pad_top = (opt.height - scaled_h) / 2;
    const int pad_bottom = opt.height - scaled_h - pad_top;

    const size_t frame_bytes =
        static_cast<size_t>(opt.frame_width) * static_cast<size_t>(opt.frame_height) * 3u;
    std::vector<uint8_t> rgb_buf(frame_bytes, static_cast<uint8_t>(opt.pad_value));

    auto validate_output = [&](const ncnn::Mat& out, int& num_classes) -> bool {
        if (out.dims != 2) {
            log_error_json("Unexpected output rank (expected 2D [num_anchors, 64+num_classes])");
            return false;
        }
        if (out.h != static_cast<int>(anchors.size())) {
            log_error_json(
                "Anchor count mismatch: got " + std::to_string(out.h) +
                ", expected " + std::to_string(anchors.size())
            );
            return false;
        }
        num_classes = out.w - 64;
        if (num_classes <= opt.target_class) {
            log_error_json(
                "Model class count " + std::to_string(num_classes) +
                " does not contain class " + std::to_string(opt.target_class)
            );
            return false;
        }
        return true;
    };

    // Warm-up & shape validation once at startup so configuration bugs fail immediately.
    ncnn::Mat warm_in = prepare_input(
        rgb_buf.data(), opt, scaled_w, scaled_h, pad_left, pad_right, pad_top, pad_bottom
    );
    ncnn::Mat warm_out;
    double warm_ms = 0.0;
    if (!run_inference(net, opt, warm_in, warm_out, warm_ms)) {
        return 4;
    }
    int num_classes = 0;
    if (!validate_output(warm_out, num_classes)) {
        return 4;
    }

    if (opt.self_test) {
        std::printf(
            "{\"type\":\"self_test\",\"status\":\"ok\",\"width\":%d,\"height\":%d,"
            "\"numAnchors\":%d,\"numClasses\":%d,\"fp16\":%s,\"threads\":%d,\"inferMs\":%.2f}\n",
            opt.width, opt.height, warm_out.h, num_classes,
            opt.fp16 ? "true" : "false", opt.threads, warm_ms
        );
        std::fflush(stdout);
        return 0;
    }

    std::printf(
        "{\"type\":\"ready\",\"width\":%d,\"height\":%d,\"frameWidth\":%d,\"frameHeight\":%d,"
        "\"scaledWidth\":%d,\"scaledHeight\":%d,\"threads\":%d,\"fp16\":%s,"
        "\"numAnchors\":%d,\"numClasses\":%d}\n",
        opt.width, opt.height, opt.frame_width, opt.frame_height,
        scaled_w, scaled_h, opt.threads, opt.fp16 ? "true" : "false",
        warm_out.h, num_classes
    );
    if (std::fflush(stdout) != 0) {
        return 0;
    }

    uint64_t seq = 0;
    while (read_exact(stdin, rgb_buf.data(), frame_bytes)) {
        ncnn::Mat in = prepare_input(
            rgb_buf.data(), opt, scaled_w, scaled_h, pad_left, pad_right, pad_top, pad_bottom
        );
        ncnn::Mat out;
        double infer_ms = 0.0;
        if (!run_inference(net, opt, in, out, infer_ms)) {
            return 5;
        }
        std::vector<Detection> dets = decode_and_nms(
            out, anchors, opt, pad_left, pad_top, scaled_w, scaled_h
        );
        ++seq;

        std::printf(
            "{\"type\":\"frame\",\"seq\":%llu,\"inferMs\":%.2f,\"detections\":[",
            static_cast<unsigned long long>(seq), infer_ms
        );
        for (size_t i = 0; i < dets.size(); ++i) {
            const Detection& d = dets[i];
            if (i > 0) std::putchar(',');
            std::printf(
                "{\"x0\":%.4f,\"y0\":%.4f,\"x1\":%.4f,\"y1\":%.4f,"
                "\"score\":%.4f,\"class\":%d,\"topClass\":%d}",
                d.x0, d.y0, d.x1, d.y1, d.score, d.cls, d.top_cls
            );
        }
        std::puts("]}");
        if (std::fflush(stdout) != 0) {
            return 0;
        }
    }

    return 0;
}
