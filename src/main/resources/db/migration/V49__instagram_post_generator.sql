CREATE TABLE instagram_post_scenarios (
    id BIGSERIAL PRIMARY KEY,
    company_id BIGINT REFERENCES companies(id),
    name VARCHAR(120) NOT NULL,
    description TEXT NOT NULL,
    is_default BOOLEAN NOT NULL DEFAULT FALSE,
    created_by_user_id BIGINT REFERENCES app_users(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_instagram_post_scenarios_scope
        CHECK ((is_default = TRUE AND company_id IS NULL) OR (is_default = FALSE AND company_id IS NOT NULL))
);

CREATE INDEX idx_instagram_post_scenarios_company
    ON instagram_post_scenarios (company_id, is_default, name);

INSERT INTO instagram_post_scenarios (company_id, name, description, is_default)
VALUES
    (
        NULL,
        'Imobiliária · Entrega de chaves',
        'Uma corretora de imóveis sorridente de uma imobiliária fictícia presenteia a cliente com o brinde selecionado durante a entrega das chaves de um apartamento novo e bem iluminado.',
        TRUE
    ),
    (
        NULL,
        'Concessionária · Entrega de veículo',
        'Um consultor de vendas de uma concessionária fictícia entrega o brinde selecionado ao cliente ao lado de um carro novo no showroom moderno da concessionária.',
        TRUE
    ),
    (
        NULL,
        'RH · Boas-vindas de colaborador',
        'Um kit corporativo de boas-vindas de uma empresa fictícia disposto sobre uma mesa de escritório organizada com notebook, destacando o brinde selecionado para um novo colaborador.',
        TRUE
    ),
    (
        NULL,
        'Hotel ou Pousada · Experiência do hóspede',
        'Ambiente acolhedor de quarto ou recepção de um hotel ou pousada fictícia onde o brinde selecionado aparece como mimo de boas-vindas para o hóspede com iluminação natural.',
        TRUE
    ),
    (
        NULL,
        'Eventos e Feiras · Estande corporativo',
        'Cena vibrante em um estande corporativo moderno de feira de negócios de uma marca fictícia, destacando o brinde selecionado sendo entregue a um visitante.',
        TRUE
    ),
    (
        NULL,
        'Escola ou Faculdade · Volta às aulas ou formatura',
        'Ambiente educacional moderno de uma escola ou faculdade fictícia com estudantes ou professores felizes segurando o brinde selecionado em uma ação de boas-vindas ou formatura.',
        TRUE
    );

CREATE TABLE product_instagram_posts (
    id BIGSERIAL PRIMARY KEY,
    company_id BIGINT NOT NULL REFERENCES companies(id),
    product_id BIGINT NOT NULL REFERENCES catalog_products(id),
    stored_image_id BIGINT REFERENCES stored_images(id) ON DELETE SET NULL,
    image_url TEXT NOT NULL,
    caption TEXT NOT NULL DEFAULT '',
    scenario_id BIGINT REFERENCES instagram_post_scenarios(id) ON DELETE SET NULL,
    scenario_name_snapshot VARCHAR(120) NOT NULL,
    reference_image_url TEXT NOT NULL,
    post_details TEXT,
    created_by_user_id BIGINT REFERENCES app_users(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_product_instagram_posts_company_product
    ON product_instagram_posts (company_id, product_id, created_at DESC);

CREATE INDEX idx_product_instagram_posts_image_url
    ON product_instagram_posts (image_url);

CREATE TABLE instagram_post_generation_usage (
    id BIGSERIAL PRIMARY KEY,
    company_id BIGINT NOT NULL REFERENCES companies(id),
    product_id BIGINT NOT NULL REFERENCES catalog_products(id),
    user_id BIGINT NOT NULL REFERENCES app_users(id),
    usage_date DATE NOT NULL,
    status VARCHAR(20) NOT NULL CHECK (status IN ('IN_PROGRESS', 'SUCCEEDED', 'FAILED')),
    provider_error_code VARCHAR(80),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    completed_at TIMESTAMPTZ
);

CREATE INDEX idx_instagram_post_generation_usage_quota
    ON instagram_post_generation_usage (company_id, usage_date, status);
