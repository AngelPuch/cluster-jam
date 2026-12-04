-- Reference tables
CREATE TABLE app.tipo_prenda (
    id SMALLINT PRIMARY KEY CHECK (id > 0),
    nombre VARCHAR(40) NOT NULL UNIQUE CHECK (btrim(nombre) <> '')
);

CREATE TABLE app.talla (
    id SMALLINT PRIMARY KEY CHECK (id > 0),
    codigo VARCHAR(12) NOT NULL UNIQUE CHECK (btrim(codigo) <> ''),
    orden SMALLINT NOT NULL UNIQUE CHECK (orden > 0)
);

CREATE TABLE app.color (
    id SMALLINT PRIMARY KEY CHECK (id > 0),
    nombre VARCHAR(40) NOT NULL UNIQUE CHECK (btrim(nombre) <> ''),
    codigo_hex CHAR(7) NOT NULL CHECK (codigo_hex ~ '^#[0-9A-F]{6}$')
);

-- Catalog core and photos
CREATE TABLE app.producto (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tipo_prenda_id SMALLINT NOT NULL REFERENCES app.tipo_prenda (id),
    nombre VARCHAR(120) NOT NULL CHECK (btrim(nombre) <> ''),
    descripcion TEXT,
    estado TEXT NOT NULL DEFAULT 'BORRADOR',
    version INTEGER NOT NULL DEFAULT 0 CHECK (version >= 0),
    creado_en TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    actualizado_en TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_producto_estado CHECK (estado IN ('BORRADOR', 'PUBLICADO', 'RETIRADO'))
);

CREATE TABLE app.variante (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    producto_id UUID NOT NULL REFERENCES app.producto (id),
    talla_id SMALLINT NOT NULL REFERENCES app.talla (id),
    color_id SMALLINT NOT NULL REFERENCES app.color (id),
    sku VARCHAR(60) NOT NULL,
    precio_base_centavos BIGINT NOT NULL CHECK (precio_base_centavos >= 0),
    estado TEXT NOT NULL DEFAULT 'BORRADOR',
    version INTEGER NOT NULL DEFAULT 0 CHECK (version >= 0),
    creado_en TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    actualizado_en TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_variante_sku UNIQUE (sku),
    CONSTRAINT uq_variante_producto_talla_color UNIQUE (producto_id, talla_id, color_id),
    CONSTRAINT ck_variante_sku CHECK (sku ~ '^[A-Z0-9][A-Z0-9_.-]{0,59}$'),
    CONSTRAINT ck_variante_estado CHECK (estado IN ('BORRADOR', 'PUBLICADO', 'RETIRADO'))
);

CREATE TABLE app.foto_producto (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    producto_id UUID NOT NULL REFERENCES app.producto (id),
    color_id SMALLINT NOT NULL REFERENCES app.color (id),
    cara TEXT NOT NULL CHECK (cara IN ('FRENTE', 'ESPALDA')),
    bucket TEXT NOT NULL CHECK (btrim(bucket) <> ''),
    objeto_clave TEXT NOT NULL CHECK (btrim(objeto_clave) <> ''),
    miniatura_objeto_clave TEXT NOT NULL CHECK (btrim(miniatura_objeto_clave) <> ''),
    activo BOOLEAN NOT NULL DEFAULT TRUE,
    version INTEGER NOT NULL DEFAULT 0 CHECK (version >= 0),
    creado_en TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    actualizado_en TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_foto_producto_color_cara UNIQUE (producto_id, color_id, cara),
    CONSTRAINT ck_foto_claves_distintas CHECK (objeto_clave <> miniatura_objeto_clave)
);

CREATE TABLE app.foto_limpieza (
    id UUID PRIMARY KEY,
    bucket TEXT NOT NULL,
    objeto_clave TEXT NOT NULL,
    miniatura_objeto_clave TEXT NOT NULL,
    limpiar_despues TIMESTAMPTZ NOT NULL,
    creado_en TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- Local admin audit
CREATE TABLE app.auditoria_local (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    actor_ref UUID NOT NULL,
    accion VARCHAR(40) NOT NULL CHECK (btrim(accion) <> ''),
    recurso VARCHAR(40) NOT NULL CHECK (btrim(recurso) <> ''),
    recurso_id UUID NOT NULL,
    detalle JSONB NOT NULL CHECK (jsonb_typeof(detalle) = 'object'),
    creado_en TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- Inventory and audited adjustments
CREATE TABLE app.inventario (
    variante_id UUID PRIMARY KEY REFERENCES app.variante (id),
    stock_fisico INTEGER NOT NULL DEFAULT 0,
    stock_reservado INTEGER NOT NULL DEFAULT 0,
    version INTEGER NOT NULL DEFAULT 0 CHECK (version >= 0),
    creado_en TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    actualizado_en TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_inventario_stock CHECK (stock_reservado >= 0 AND stock_fisico >= stock_reservado)
);

CREATE TABLE app.movimiento_inventario (
    id UUID PRIMARY KEY,
    variante_id UUID NOT NULL REFERENCES app.inventario (variante_id),
    tipo VARCHAR(16) NOT NULL CHECK (tipo = 'AJUSTE'),
    cantidad_delta INTEGER NOT NULL CHECK (cantidad_delta BETWEEN -1000000 AND 1000000 AND cantidad_delta <> 0),
    motivo VARCHAR(200) NOT NULL CHECK (btrim(motivo) <> '' AND motivo !~ '[[:cntrl:]]'),
    actor_ref UUID NOT NULL,
    fisico_antes INTEGER NOT NULL CHECK (fisico_antes >= 0),
    fisico_despues INTEGER NOT NULL,
    reservado INTEGER NOT NULL CHECK (reservado >= 0),
    version_despues INTEGER NOT NULL CHECK (version_despues > 0),
    creado_en TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_movimiento_saldos CHECK (
        fisico_antes >= reservado AND fisico_despues >= reservado
        AND fisico_despues::bigint = fisico_antes::bigint + cantidad_delta::bigint
    ),
    CONSTRAINT uq_movimiento_variante_version UNIQUE (variante_id, version_despues)
);

CREATE TABLE app.idempotencia_ajuste (
    actor_ref UUID NOT NULL,
    operacion VARCHAR(40) NOT NULL CHECK (operacion = 'ADJUST_INVENTORY_V1'),
    clave UUID NOT NULL,
    solicitud_hash CHAR(64) NOT NULL CHECK (solicitud_hash ~ '^[0-9a-f]{64}$'),
    movimiento_id UUID NOT NULL UNIQUE,
    creado_en TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (actor_ref, operacion, clave),
    CONSTRAINT fk_idempotencia_movimiento FOREIGN KEY (movimiento_id)
        REFERENCES app.movimiento_inventario (id) DEFERRABLE INITIALLY DEFERRED
);

-- Messaging outbox/inbox and stock reservations
CREATE TABLE app.outbox_catalogo (
    id UUID PRIMARY KEY,
    exchange VARCHAR(80) NOT NULL,
    routing_key VARCHAR(120) NOT NULL,
    cuerpo JSONB NOT NULL CHECK (jsonb_typeof(cuerpo) = 'object'),
    estado VARCHAR(16) NOT NULL DEFAULT 'PENDING' CHECK (estado IN ('PENDING', 'PUBLISHED')),
    creado_en TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    publicado_en TIMESTAMPTZ
);

CREATE TABLE app.inbox_catalogo (
    consumidor VARCHAR(100) NOT NULL,
    message_id UUID NOT NULL,
    order_id UUID NOT NULL,
    resultado_id UUID NOT NULL,
    procesado_en TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (consumidor, message_id),
    CONSTRAINT uq_inbox_catalogo_operacion_pedido UNIQUE (consumidor, order_id),
    CONSTRAINT fk_inbox_catalogo_resultado FOREIGN KEY (resultado_id)
        REFERENCES app.outbox_catalogo (id) DEFERRABLE INITIALLY DEFERRED
);

CREATE TABLE app.reserva (
    id UUID PRIMARY KEY,
    order_id UUID NOT NULL UNIQUE,
    estado VARCHAR(16) NOT NULL DEFAULT 'ACTIVA'
        CHECK (estado IN ('ACTIVA', 'CONFIRMADA', 'LIBERADA', 'EXPIRADA', 'CONSUMIDA')),
    creado_en TIMESTAMPTZ NOT NULL,
    expira_en TIMESTAMPTZ NOT NULL,
    payment_id UUID,
    ultimo_evento_id UUID,
    CHECK (expira_en > creado_en),
    CONSTRAINT fk_reserva_ultimo_evento FOREIGN KEY (ultimo_evento_id)
        REFERENCES app.outbox_catalogo (id) DEFERRABLE INITIALLY DEFERRED,
    CONSTRAINT ck_reserva_pago_confirmado
        CHECK (estado NOT IN ('CONFIRMADA', 'CONSUMIDA') OR payment_id IS NOT NULL)
);

CREATE TABLE app.detalle_reserva (
    reserva_id UUID NOT NULL REFERENCES app.reserva (id),
    variante_id UUID NOT NULL REFERENCES app.inventario (variante_id),
    cantidad INTEGER NOT NULL CHECK (cantidad > 0),
    precio_base_centavos BIGINT NOT NULL CHECK (precio_base_centavos BETWEEN 1 AND 10000000),
    PRIMARY KEY (reserva_id, variante_id)
);

-- Indexes
CREATE INDEX ix_producto_tipo ON app.producto (tipo_prenda_id);
CREATE INDEX ix_producto_publicado_nombre
    ON app.producto (lower(nombre), id) WHERE estado = 'PUBLICADO';
CREATE INDEX ix_variante_talla ON app.variante (talla_id);
CREATE INDEX ix_variante_color ON app.variante (color_id);
CREATE INDEX ix_variante_publicada_precio
    ON app.variante (producto_id, precio_base_centavos, id) WHERE estado = 'PUBLICADO';
CREATE INDEX ix_variante_producto_id ON app.variante (producto_id, id);
CREATE INDEX ix_foto_producto_color ON app.foto_producto (color_id);
CREATE INDEX ix_foto_limpieza_fecha ON app.foto_limpieza (limpiar_despues);
CREATE INDEX ix_auditoria_recurso ON app.auditoria_local (recurso, recurso_id, creado_en);
CREATE INDEX ix_outbox_catalogo_pendiente ON app.outbox_catalogo (creado_en, id)
    WHERE estado = 'PENDING';
CREATE INDEX ix_reserva_activa_expiracion ON app.reserva (expira_en, id) WHERE estado = 'ACTIVA';
