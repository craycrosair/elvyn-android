#include "elvyn_photos.h"

#include "mtmd.h"

namespace elvyn {
namespace {

// About 0.6 million pixels for the readers in the catalog: enough for a page of text, and still read in seconds.
constexpr int kMostTokens = 560;

struct ReaderGuard {
    mtmd_context *ctx;
    ~ReaderGuard() { mtmd_free(ctx); }
};
struct BitmapGuard {
    mtmd_bitmap *bitmap;
    ~BitmapGuard() { mtmd_bitmap_free(bitmap); }
};
struct ChunksGuard {
    mtmd_input_chunks *chunks;
    ~ChunksGuard() { mtmd_input_chunks_free(chunks); }
};

} // namespace

std::unique_ptr<Photo> read_photo(const llama_model *model, const std::string &reader_path, const std::string &id,
                                  const uint8_t *rgb, uint32_t width, uint32_t height, int32_t threads, std::string *why) {
    const auto fail = [&](const char *reason) {
        if (why != nullptr) *why = reason;
        return nullptr;
    };
    mtmd_context_params params = mtmd_context_params_default();
    params.use_gpu = false;
    params.print_timings = false;
    params.warmup = false;
    params.n_threads = threads;
    params.image_max_tokens = kMostTokens;
    const ReaderGuard reader{mtmd_init_from_file(reader_path.c_str(), model, params)};
    if (reader.ctx == nullptr || !mtmd_support_vision(reader.ctx)) return fail("The photo reader does not fit this model.");

    const BitmapGuard bitmap{mtmd_bitmap_init(width, height, rgb)};
    if (bitmap.bitmap == nullptr) return fail("The photo cannot be used.");
    mtmd_input_part part{};
    part.bitmap = bitmap.bitmap;
    const mtmd_input_part *const parts[] = {&part};
    const ChunksGuard chunks{mtmd_input_chunks_init()};
    if (mtmd_tokenize_from_parts(reader.ctx, chunks.chunks, parts, 1, /*add_special=*/false) != 0) return fail("The photo cannot be used.");

    auto photo = std::make_unique<Photo>();
    photo->id = id;
    photo->n_embd = llama_model_n_embd_inp(model);
    const size_t n_chunks = mtmd_input_chunks_size(chunks.chunks);
    for (size_t c = 0; c < n_chunks; ++c) {
        const mtmd_input_chunk *chunk = mtmd_input_chunks_get(chunks.chunks, c);
        if (mtmd_input_chunk_get_type(chunk) == MTMD_INPUT_CHUNK_TYPE_TEXT) {
            size_t n = 0;
            const llama_token *tokens = mtmd_input_chunk_get_tokens_text(chunk, &n);
            auto &marks = photo->n_tokens == 0 ? photo->before : photo->after;
            marks.insert(marks.end(), tokens, tokens + n);
            continue;
        }
        // Readers that cut a photo into several pictures would need marks in between. None in the catalog does.
        if (photo->n_tokens > 0 || mtmd_input_chunk_get_type(chunk) != MTMD_INPUT_CHUNK_TYPE_IMAGE) return fail("This model reads photos in a way that is not supported.");
        if (mtmd_decode_use_non_causal(reader.ctx, chunk)) return fail("This model reads photos in a way that is not supported.");
        photo->n_tokens = static_cast<int32_t>(mtmd_input_chunk_get_n_tokens(chunk));
        photo->n_pos = mtmd_input_chunk_get_n_pos(chunk);
        if (mtmd_decode_use_mrope(reader.ctx)) {
            const mtmd_image_tokens *image = mtmd_input_chunk_get_tokens_image(chunk);
            photo->grid.reserve(static_cast<size_t>(photo->n_tokens) * 4);
            for (int32_t i = 0; i < photo->n_tokens; ++i) {
                const mtmd_decoder_pos p = mtmd_image_tokens_get_decoder_pos(image, 0, static_cast<size_t>(i));
                for (const uint32_t axis : {p.t, p.y, p.x, p.z}) photo->grid.push_back(static_cast<int32_t>(axis));
            }
        }
        if (mtmd_encode_chunk(reader.ctx, chunk) != 0) return fail("The photo could not be read.");
        const float *rows = mtmd_get_output_embd(reader.ctx);
        photo->rows.assign(rows, rows + static_cast<size_t>(photo->n_tokens) * static_cast<size_t>(photo->n_embd));
    }
    if (photo->n_tokens == 0) return fail("The photo cannot be used.");
    return photo;
}

} // namespace elvyn
