GRANT SELECT (installed_rank, version, type, script, success)
    ON app.flyway_schema_history TO app_catalogo;

GRANT SELECT ON app.tipo_prenda, app.talla, app.color TO app_catalogo;

GRANT SELECT ON app.producto, app.variante TO app_catalogo;

GRANT INSERT (id, tipo_prenda_id, nombre, descripcion, estado, version),
    UPDATE (tipo_prenda_id, nombre, descripcion, estado, version, actualizado_en)
    ON app.producto TO app_catalogo;

GRANT INSERT (id, producto_id, talla_id, color_id, sku, precio_base_centavos, estado, version),
    UPDATE (precio_base_centavos, estado, version, actualizado_en)
    ON app.variante TO app_catalogo;

GRANT SELECT, INSERT ON app.foto_producto TO app_catalogo;
GRANT UPDATE (bucket, objeto_clave, miniatura_objeto_clave, activo, version, actualizado_en)
    ON app.foto_producto TO app_catalogo;

GRANT SELECT, INSERT, DELETE ON app.foto_limpieza TO app_catalogo;
GRANT UPDATE (limpiar_despues) ON app.foto_limpieza TO app_catalogo;

GRANT INSERT (id, actor_ref, accion, recurso, recurso_id, detalle)
    ON app.auditoria_local TO app_catalogo;

GRANT SELECT (variante_id, stock_fisico, stock_reservado, version, actualizado_en),
    INSERT (variante_id),
    UPDATE (stock_fisico, stock_reservado, version, actualizado_en)
    ON app.inventario TO app_catalogo;

GRANT SELECT, INSERT ON app.movimiento_inventario, app.idempotencia_ajuste TO app_catalogo;

GRANT SELECT, INSERT ON app.outbox_catalogo, app.inbox_catalogo, app.reserva, app.detalle_reserva
    TO app_catalogo;
GRANT UPDATE (estado, publicado_en) ON app.outbox_catalogo TO app_catalogo;
GRANT UPDATE (estado, payment_id, ultimo_evento_id) ON app.reserva TO app_catalogo;
