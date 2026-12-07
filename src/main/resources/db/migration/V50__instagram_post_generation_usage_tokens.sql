ALTER TABLE instagram_post_generation_usage
    ADD COLUMN provider VARCHAR(40),
    ADD COLUMN model VARCHAR(80),
    ADD COLUMN input_tokens INTEGER,
    ADD COLUMN output_tokens INTEGER,
    ADD COLUMN total_tokens INTEGER,
    ADD COLUMN input_text_tokens INTEGER,
    ADD COLUMN input_image_tokens INTEGER;
