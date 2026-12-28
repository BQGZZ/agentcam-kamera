// SPDX-FileCopyrightText: 2026 AgentKamera Contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * Standalone C++17 golden-vector verifier for highlight_reconstruction_core.
 *
 * Zero external JSON library (self-contained recursive-descent JSON parser for strict RFC 8259 JSON).
 * Directly loads core-color/src/test/resources/golden/highlight_reconstruction_v1.json and checks:
 * - defaultConfig matches C++ defaults
 * - all cases (8 in current golden file; >=5 contract) run within maxAbsTolerance and <= 1e-4
 * - required 5 scenarios present, names unique, mustChange scenarios actually modify samples
 * - input arrays bit-exact unmodified (memcmp)
 * - output finite, size-exact, vector API == pointer API bitwise
 * - unclipped pixels and unsaturated channels bit-exact; unclipped_identity bit-exact
 * - boundary no-overrun via surrounding guard sentinels + ASan/UBSan clean execution (when enabled)
 * - huge searchRadius / minSamples do not overflow int or OOM scratch, never touch out-of-bounds memory
 * - invalid args throw before writing a single byte of output.
 */

#include "../../main/cpp/highlight_reconstruction_core.h"

#include <cerrno>
#include <cmath>
#include <cstdint>
#include <cstdlib>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <iostream>
#include <limits>
#include <map>
#include <sstream>
#include <stdexcept>
#include <string>
#include <vector>

namespace {

struct JsonValue {
    enum class Type { Null, Bool, Number, String, Array, Object };
    Type type = Type::Null;
    bool boolean = false;
    double number = 0.0;
    std::string str;
    std::vector<JsonValue> arr;
    std::map<std::string, JsonValue> obj;

    const JsonValue& at(const std::string& key) const {
        if (type != Type::Object) throw std::runtime_error("Expected JSON object for key " + key);
        auto it = obj.find(key);
        if (it == obj.end()) throw std::runtime_error("Missing JSON key: " + key);
        return it->second;
    }

    int asInt() const {
        if (type != Type::Number) throw std::runtime_error("Expected JSON number for int");
        return static_cast<int>(number);
    }

    float asFloat() const {
        if (type != Type::Number) throw std::runtime_error("Expected JSON number for float");
        const float f = static_cast<float>(number);
        if (!std::isfinite(f)) throw std::runtime_error("Non-finite float in JSON");
        return f;
    }

    const std::string& asString() const {
        if (type != Type::String) throw std::runtime_error("Expected JSON string");
        return str;
    }

    const std::vector<JsonValue>& asArray() const {
        if (type != Type::Array) throw std::runtime_error("Expected JSON array");
        return arr;
    }
};

class JsonParser {
public:
    explicit JsonParser(const std::string& text) : s_(text) {}

    JsonValue parse() {
        skipWs();
        JsonValue v = parseValue(0);
        skipWs();
        if (pos_ != s_.size()) throw std::runtime_error("Trailing characters after JSON root");
        return v;
    }

private:
    const std::string& s_;
    std::size_t pos_ = 0;

    [[noreturn]] void error(const std::string& msg) const {
        throw std::runtime_error("JSON parse error at offset " + std::to_string(pos_) + ": " + msg);
    }

    void skipWs() {
        while (pos_ < s_.size()) {
            char c = s_[pos_];
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') ++pos_;
            else break;
        }
    }

    char peek() const {
        if (pos_ >= s_.size()) throw std::runtime_error("Unexpected end of JSON");
        return s_[pos_];
    }

    bool consumeLiteral(const char* lit) {
        std::size_t n = std::strlen(lit);
        if (s_.compare(pos_, n, lit) == 0) {
            pos_ += n;
            return true;
        }
        return false;
    }

    static void appendUtf8(std::string& out, std::uint32_t cp) {
        if (cp <= 0x7F) {
            out.push_back(static_cast<char>(cp));
        } else if (cp <= 0x7FF) {
            out.push_back(static_cast<char>(0xC0 | (cp >> 6)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        } else if (cp <= 0xFFFF) {
            out.push_back(static_cast<char>(0xE0 | (cp >> 12)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        } else {
            out.push_back(static_cast<char>(0xF0 | (cp >> 18)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 12) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        }
    }

    std::uint32_t parseHex4() {
        if (pos_ + 4 > s_.size()) error("truncated \\u escape");
        std::uint32_t v = 0;
        for (int i = 0; i < 4; ++i) {
            char c = s_[pos_++];
            int d = -1;
            if (c >= '0' && c <= '9') d = c - '0';
            else if (c >= 'a' && c <= 'f') d = c - 'a' + 10;
            else if (c >= 'A' && c <= 'F') d = c - 'A' + 10;
            if (d < 0) error("bad hex digit in \\u escape");
            v = (v << 4) | static_cast<std::uint32_t>(d);
        }
        return v;
    }

    std::string parseString() {
        if (peek() != '"') error("expected string");
        ++pos_;
        std::string out;
        while (true) {
            if (pos_ >= s_.size()) error("unterminated string");
            unsigned char c = static_cast<unsigned char>(s_[pos_++]);
            if (c == '"') break;
            if (c < 0x20) error("unescaped control char in string");
            if (c != '\\') {
                out.push_back(static_cast<char>(c));
                continue;
            }
            if (pos_ >= s_.size()) error("truncated escape");
            char esc = s_[pos_++];
            switch (esc) {
                case '"': out.push_back('"'); break;
                case '\\': out.push_back('\\'); break;
                case '/': out.push_back('/'); break;
                case 'b': out.push_back('\b'); break;
                case 'f': out.push_back('\f'); break;
                case 'n': out.push_back('\n'); break;
                case 'r': out.push_back('\r'); break;
                case 't': out.push_back('\t'); break;
                case 'u': {
                    std::uint32_t cp = parseHex4();
                    if (cp >= 0xD800 && cp <= 0xDBFF) {
                        if (pos_ + 2 > s_.size() || s_[pos_] != '\\' || s_[pos_ + 1] != 'u') {
                            error("high surrogate without pair");
                        }
                        pos_ += 2;
                        std::uint32_t low = parseHex4();
                        if (low < 0xDC00 || low > 0xDFFF) error("invalid low surrogate");
                        cp = 0x10000u + ((cp - 0xD800u) << 10) + (low - 0xDC00u);
                    } else if (cp >= 0xDC00 && cp <= 0xDFFF) {
                        error("unpaired low surrogate");
                    }
                    appendUtf8(out, cp);
                    break;
                }
                default: error("unknown escape sequence");
            }
        }
        return out;
    }

    JsonValue parseNumber() {
        std::size_t start = pos_;
        if (pos_ < s_.size() && s_[pos_] == '-') ++pos_;
        if (pos_ >= s_.size()) error("truncated number");
        if (s_[pos_] == '0') {
            ++pos_;
        } else if (s_[pos_] >= '1' && s_[pos_] <= '9') {
            while (pos_ < s_.size() && s_[pos_] >= '0' && s_[pos_] <= '9') ++pos_;
        } else {
            error("invalid number integer part");
        }
        if (pos_ < s_.size() && s_[pos_] == '.') {
            ++pos_;
            std::size_t fracStart = pos_;
            while (pos_ < s_.size() && s_[pos_] >= '0' && s_[pos_] <= '9') ++pos_;
            if (pos_ == fracStart) error("empty fractional part");
        }
        if (pos_ < s_.size() && (s_[pos_] == 'e' || s_[pos_] == 'E')) {
            ++pos_;
            if (pos_ < s_.size() && (s_[pos_] == '+' || s_[pos_] == '-')) ++pos_;
            std::size_t expStart = pos_;
            while (pos_ < s_.size() && s_[pos_] >= '0' && s_[pos_] <= '9') ++pos_;
            if (pos_ == expStart) error("empty exponent");
        }
        std::string token = s_.substr(start, pos_ - start);
        errno = 0;
        char* end = nullptr;
        double d = std::strtod(token.c_str(), &end);
        if (end != token.c_str() + token.size() || !std::isfinite(d)) error("non-finite number");
        JsonValue v;
        v.type = JsonValue::Type::Number;
        v.number = d;
        return v;
    }

    JsonValue parseValue(int depth) {
        if (depth > 64) error("nesting depth exceeds 64");
        skipWs();
        char c = peek();
        JsonValue v;
        if (c == '{') {
            v.type = JsonValue::Type::Object;
            ++pos_;
            skipWs();
            if (peek() == '}') { ++pos_; return v; }
            while (true) {
                skipWs();
                std::string key = parseString();
                skipWs();
                if (peek() != ':') error("expected ':' after object key");
                ++pos_;
                JsonValue child = parseValue(depth + 1);
                v.obj[key] = std::move(child);
                skipWs();
                char sep = peek();
                ++pos_;
                if (sep == '}') break;
                if (sep != ',') error("expected ',' or '}' in object");
            }
            return v;
        }
        if (c == '[') {
            v.type = JsonValue::Type::Array;
            ++pos_;
            skipWs();
            if (peek() == ']') { ++pos_; return v; }
            while (true) {
                v.arr.push_back(parseValue(depth + 1));
                skipWs();
                char sep = peek();
                ++pos_;
                if (sep == ']') break;
                if (sep != ',') error("expected ',' or ']' in array");
            }
            return v;
        }
        if (c == '"') {
            v.type = JsonValue::Type::String;
            v.str = parseString();
            return v;
        }
        if (c == 't' && consumeLiteral("true")) { v.type = JsonValue::Type::Bool; v.boolean = true; return v; }
        if (c == 'f' && consumeLiteral("false")) { v.type = JsonValue::Type::Bool; v.boolean = false; return v; }
        if (c == 'n' && consumeLiteral("null")) { v.type = JsonValue::Type::Null; return v; }
        if (c == '-' || (c >= '0' && c <= '9')) return parseNumber();
        error(std::string("unexpected character '") + c + "'");
    }
};

std::vector<float> toFloatVec(const JsonValue& arr) {
    const auto& a = arr.asArray();
    std::vector<float> out;
    out.reserve(a.size());
    for (const auto& el : a) out.push_back(el.asFloat());
    return out;
}

void requireTrue(bool cond, const std::string& msg) {
    if (!cond) throw std::runtime_error("ASSERT FAILED: " + msg);
}

template <typename Fn>
bool throwsStdException(Fn&& fn) {
    try {
        fn();
        return false;
    } catch (const std::exception&) {
        return true;
    }
}

void runBoundaryAndInvalidInputTests(const kamera::color::HighlightReconstructionConfig& baseCfg) {
    using namespace kamera::color;
    (void)baseCfg;

    // 1x1 single-channel clip -> pure fallback path at image boundary (zero neighbors).
    {
        std::vector<float> input = {1.5f, 0.4f, 0.5f};
        std::vector<float> before = input;
        std::vector<float> cw = {1.0f, 1.0f, 1.0f};
        std::vector<float> out = reconstructHighlight(input, 1, 1, cw);
        requireTrue(std::memcmp(input.data(), before.data(), 3 * sizeof(float)) == 0, "1x1 input mutated");
        requireTrue(out.size() == 3, "1x1 output size wrong");
        for (float v : out) requireTrue(std::isfinite(v), "1x1 output non-finite");
        requireTrue(out[0] >= input[0], "saturated R darkened below input");
        requireTrue(out[1] == input[1] && out[2] == input[2], "unsaturated GB changed in 1x1");
    }

    // Huge searchRadius (int32 near max) on tiny image -> int64 clamp math must prevent int overflow and OOM.
    {
        std::vector<float> input(4 * 4 * 3, 0.5f);
        for (int p = 0; p < 16; p += 2) input[p * 3] = 2.0f; // half red clipped
        HighlightReconstructionConfig cfg;
        cfg.searchRadius = std::numeric_limits<int32_t>::max() - 1;
        cfg.minSamples = std::numeric_limits<int32_t>::max(); // force fallback path
        std::vector<float> cw = {1.0f, 1.0f, 1.0f};
        std::vector<float> out = reconstructHighlight(input, 4, 4, cw, cfg);
        for (float v : out) requireTrue(std::isfinite(v), "huge radius output non-finite");

        HighlightReconstructionConfig cfgSmallMin = cfg;
        cfgSmallMin.minSamples = 1;
        std::vector<float> out2 = reconstructHighlight(input, 4, 4, cw, cfgSmallMin);
        for (float v : out2) requireTrue(std::isfinite(v), "huge radius small minSamples output non-finite");
    }

    // Guard-sentinel boundary check on pointer API (detects ANY write outside output range, even without ASan).
    {
        const int w = 5, h = 4;
        const std::size_t count = static_cast<std::size_t>(w * h * 3);
        std::vector<float> input(count, 0.3f);
        for (std::size_t i = 0; i < count; i += 3) input[i] = 3.0f;
        std::vector<float> cw = {1.0f, 1.2f, 0.9f};
        const std::size_t guardElems = 8;
        const float sentinel = -123456.0f;
        std::vector<float> padded(guardElems + count + guardElems, sentinel);
        float* outPtr = padded.data() + guardElems;

        reconstructHighlightInto(input.data(), input.size(), w, h, cw.data(), cw.size(), outPtr, count);

        for (std::size_t i = 0; i < guardElems; ++i) {
            requireTrue(padded[i] == sentinel && padded[guardElems + count + i] == sentinel,
                        "guard sentinel overwritten -> buffer overrun!");
        }

        // Invalid calls must throw BEFORE writing even one byte of output.
        std::vector<float> untouched(padded.size());
        std::memcpy(untouched.data(), padded.data(), padded.size() * sizeof(float));
        requireTrue(throwsStdException([&] {
            reconstructHighlightInto(input.data(), input.size(), w, h, cw.data(), cw.size(), outPtr, count - 1);
        }), "short outputCapacity must throw");
        requireTrue(std::memcmp(padded.data(), untouched.data(), padded.size() * sizeof(float)) == 0,
                    "failed call modified output buffer before throwing!");

        auto expectInvalid = [&](const std::vector<float>& in, int32_t width, int32_t height,
                                 const std::vector<float>& clip, const HighlightReconstructionConfig& cfg) {
            std::vector<float> outCopy(count, sentinel);
            requireTrue(throwsStdException([&] {
                reconstructHighlight(in, width, height, clip, cfg);
                reconstructHighlightInto(in.data(), in.size(), width, height, clip.data(), clip.size(),
                                         outCopy.data(), outCopy.size(), cfg);
            }), "expected invalid_argument not thrown");
            for (float v : outCopy) requireTrue(v == sentinel, "outCopy sentinel changed");
        };

        expectInvalid(input, 0, h, cw, HighlightReconstructionConfig{});
        expectInvalid(input, w, h - 1, cw, HighlightReconstructionConfig{}); // size mismatch
        expectInvalid(input, w, h, {0.0f, 1.0f, 1.0f}, HighlightReconstructionConfig{});
        expectInvalid(input, w, h, {std::numeric_limits<float>::quiet_NaN(), 1.0f, 1.0f}, HighlightReconstructionConfig{});
        std::vector<float> nanIn = input;
        nanIn[5] = std::numeric_limits<float>::infinity();
        expectInvalid(nanIn, w, h, cw, HighlightReconstructionConfig{});

        HighlightReconstructionConfig badCfg = HighlightReconstructionConfig{};
        badCfg.searchRadius = 0;
        expectInvalid(input, w, h, cw, badCfg);
        badCfg = HighlightReconstructionConfig{};
        badCfg.neutralBlendStart = 1.3f;
        badCfg.neutralBlendFull = 1.2f;
        expectInvalid(input, w, h, cw, badCfg);

        requireTrue(throwsStdException([&] {
            combineHighlightChannelEstimates(1.0f, 1.0f, nullptr, 0, 8.0f);
        }), "empty candidates must throw");

        // Overlapping output (including exact in-place) must throw BEFORE writing a single byte.
        std::vector<float> inPlaceBuf = input;
        std::vector<float> inPlaceBefore = inPlaceBuf;
        requireTrue(throwsStdException([&] {
            reconstructHighlightInto(inPlaceBuf.data(), inPlaceBuf.size(), w, h, cw.data(), cw.size(),
                                     inPlaceBuf.data(), inPlaceBuf.size());
        }), "in-place overlapping call must throw invalid_argument");
        requireTrue(std::memcmp(inPlaceBuf.data(), inPlaceBefore.data(), inPlaceBuf.size() * sizeof(float)) == 0,
                    "in-place rejected call mutated buffer");

        // Partial overlap: output starts 1 float inside input's backing buffer.
        std::vector<float> sharedBacking(count + 8, 0.5f);
        std::vector<float> sharedBefore = sharedBacking;
        requireTrue(throwsStdException([&] {
            reconstructHighlightInto(sharedBacking.data(), count, w, h, cw.data(), cw.size(),
                                     sharedBacking.data() + 1, count);
        }), "partially overlapping output must throw invalid_argument");
        requireTrue(std::memcmp(sharedBacking.data(), sharedBefore.data(), sharedBacking.size() * sizeof(float)) == 0,
                    "partial overlap rejected call mutated buffer");
    }
}

} // namespace

int main(int argc, char** argv) {
    try {
        using namespace kamera::color;
        std::string jsonPath = (argc >= 2)
            ? argv[1]
            : "core-color/src/test/resources/golden/highlight_reconstruction_v1.json";
        std::ifstream in(jsonPath, std::ios::binary);
        if (!in) {
            throw std::runtime_error("Cannot open golden JSON file: " + jsonPath);
        }
        std::ostringstream ss;
        ss << in.rdbuf();
        const std::string raw = ss.str();

        // Same guard as Kotlin HighlightReconstructionGoldenTest.loadRoot()
        requireTrue(raw.find("NaN") == std::string::npos && raw.find("Infinity") == std::string::npos,
                    "Golden JSON must not contain NaN or Infinity literals");

        JsonValue root = JsonParser(raw).parse();
        requireTrue(root.at("schemaVersion").asInt() == 1, "schemaVersion must be 1");
        requireTrue(root.at("algorithm").asString() == "HighlightReconstruction.reconstruct", "algorithm mismatch");

        const JsonValue& cfgNode = root.at("defaultConfig");
        HighlightReconstructionConfig defaultCfg;
        requireTrue(defaultCfg.searchRadius == cfgNode.at("searchRadius").asInt(), "default searchRadius mismatch");
        requireTrue(defaultCfg.minSamples == cfgNode.at("minSamples").asInt(), "default minSamples mismatch");
        requireTrue(defaultCfg.maxRecoveryGain == cfgNode.at("maxRecoveryGain").asFloat(), "default maxRecoveryGain mismatch");
        requireTrue(defaultCfg.neutralBlendStart == cfgNode.at("neutralBlendStart").asFloat(), "default neutralBlendStart mismatch");
        requireTrue(defaultCfg.neutralBlendFull == cfgNode.at("neutralBlendFull").asFloat(), "default neutralBlendFull mismatch");
        requireTrue(defaultCfg.ratioEpsilon == cfgNode.at("ratioEpsilon").asFloat(), "default ratioEpsilon mismatch");

        const auto& cases = root.at("cases").asArray();
        requireTrue(cases.size() >= 5u, "Expected at least 5 golden cases");

        std::vector<std::string> requiredNames = {
            "unclipped_identity", "single_channel_sky_clip", "dual_channel_neon_clip",
            "triple_channel_overexposed", "edge_and_corner_clip",
        };
        std::map<std::string, bool> seenNames;
        const std::vector<std::string> mustChange = {
            "single_channel_sky_clip", "dual_channel_neon_clip", "edge_and_corner_clip", "recovery_gain_cap",
        };

        std::cout << "HighlightReconstruction C++17 golden report (" << cases.size() << " cases loaded):\n";
        for (const auto& c : cases) {
            const std::string name = c.at("name").asString();
            requireTrue(!seenNames.count(name), "duplicate case name " + name);
            seenNames[name] = true;
            const int32_t width = c.at("width").asInt();
            const int32_t height = c.at("height").asInt();
            const std::vector<float> clipWhite = toFloatVec(c.at("clipWhite"));
            const std::vector<float> input = toFloatVec(c.at("inputRgb"));
            const std::vector<float> expected = toFloatVec(c.at("expectedRgb"));
            const float tolerance = c.at("maxAbsTolerance").asFloat();

            requireTrue(width > 0 && height > 0, name + " non-positive dimensions");
            requireTrue(clipWhite.size() == 3u, name + " clipWhite size != 3");
            requireTrue(input.size() == static_cast<std::size_t>(width) * static_cast<std::size_t>(height) * 3u,
                        name + " input size mismatch");
            requireTrue(expected.size() == input.size(), name + " expected size mismatch");
            requireTrue(tolerance > 0.0f && tolerance <= 1e-4f, name + " maxAbsTolerance > 1e-4 ceiling");
            for (float v : input) requireTrue(std::isfinite(v), name + " non-finite input");
            for (float v : expected) requireTrue(std::isfinite(v), name + " non-finite expected");

            std::vector<float> inputSnapshot(input.size());
            std::memcpy(inputSnapshot.data(), input.data(), input.size() * sizeof(float));

            std::vector<float> actual = reconstructHighlight(input, width, height, clipWhite, defaultCfg);
            std::vector<float> actualPtr(input.size(), 0.0f);
            reconstructHighlightInto(input.data(), input.size(), width, height, clipWhite.data(), clipWhite.size(),
                                     actualPtr.data(), actualPtr.size(), defaultCfg);

            requireTrue(std::memcmp(input.data(), inputSnapshot.data(), input.size() * sizeof(float)) == 0,
                        name + " input was mutated");
            requireTrue(actual.size() == input.size(), name + " actual size mismatch");
            requireTrue(std::memcmp(actual.data(), actualPtr.data(), actual.size() * sizeof(float)) == 0,
                        name + " vector API and pointer API outputs differ bitwise");

            float maxAbsDiff = 0.0f;
            std::size_t actualChangedCount = 0;
            std::size_t expectedChangedCount = 0;
            for (std::size_t k = 0; k < actual.size(); ++k) {
                requireTrue(std::isfinite(actual[k]), name + " output non-finite at " + std::to_string(k));
                const float diff = std::fabs(actual[k] - expected[k]);
                if (diff > maxAbsDiff) maxAbsDiff = diff;
                requireTrue(diff <= tolerance && diff <= 1e-4f,
                            name + "[" + std::to_string(k) + "] diff exceeds tolerance (1e-4)");
                if (std::fabs(input[k] - actual[k]) > 1e-5f) actualChangedCount++;
                if (std::fabs(input[k] - expected[k]) > 1e-5f) expectedChangedCount++;
            }

            // Structural invariants: unsaturated pixels and unsaturated channels bit-identical.
            for (int p = 0; p < width * height; ++p) {
                const std::size_t base = static_cast<std::size_t>(p * 3);
                const bool satR = isHighlightClipped(input[base], clipWhite[0]);
                const bool satG = isHighlightClipped(input[base + 1], clipWhite[1]);
                const bool satB = isHighlightClipped(input[base + 2], clipWhite[2]);
                if (!satR) requireTrue(std::memcmp(&actual[base], &input[base], sizeof(float)) == 0, name + " unsat R altered");
                if (!satG) requireTrue(std::memcmp(&actual[base + 1], &input[base + 1], sizeof(float)) == 0, name + " unsat G altered");
                if (!satB) requireTrue(std::memcmp(&actual[base + 2], &input[base + 2], sizeof(float)) == 0, name + " unsat B altered");
            }

            if (name == "unclipped_identity") {
                requireTrue(std::memcmp(actual.data(), input.data(), input.size() * sizeof(float)) == 0,
                            "unclipped_identity is not bit-exact identity");
            }
            for (const auto& mc : mustChange) {
                if (name == mc) {
                    requireTrue(expectedChangedCount > 0u, name + " golden expected is pure identity");
                    requireTrue(actualChangedCount > 0u, name + " C++ port is degenerate all-identity");
                }
            }

            char line[256];
            std::snprintf(line, sizeof(line), "  [OK] %-32s maxAbsDiff=%.8g  tol=%.1e  changed=%zu/%zu\n",
                          name.c_str(), static_cast<double>(maxAbsDiff), static_cast<double>(tolerance),
                          actualChangedCount, actual.size());
            std::cout << line;
        }

        for (const auto& r : requiredNames) {
            requireTrue(seenNames.count(r), "Missing required scenario " + r);
        }

        runBoundaryAndInvalidInputTests(defaultCfg);
        std::cout << "Boundary, guard-sentinel, overflow-safety and non-mutation tests: [OK]\n";
        std::cout << "ALL HIGHLIGHT RECONSTRUCTION C++17 CHECKS PASSED (" << cases.size() << "/" << cases.size()
                  << " golden cases + boundary suite).\n";
        return 0;
    } catch (const std::exception& e) {
        std::cerr << "FAILED: " << e.what() << '\n';
        return 1;
    }
}
