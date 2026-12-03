-- Read-only comparison on the existing local product database.
-- Repeat after warmup; row-loop counts are more portable than one timing sample.
SELECT 'original-join-before-offset' AS experiment;
EXPLAIN ANALYZE
SELECT p.id,p.name,p.description,p.price_amount,p.price_currency,p.sku,
       p.image_url,p.status,p.seller_user_id,c.id,c.name,b.id,b.name
FROM ecommerce_product.products p
LEFT JOIN ecommerce_product.categories c ON c.id=p.category_id
LEFT JOIN ecommerce_product.brands b ON b.id=p.brand_id
ORDER BY p.id ASC LIMIT 100 OFFSET 14000;

SELECT 'page-ids-before-joins' AS experiment;
EXPLAIN ANALYZE
SELECT p.id,p.name,p.description,p.price_amount,p.price_currency,p.sku,
       p.image_url,p.status,p.seller_user_id,c.id,c.name,b.id,b.name
FROM (SELECT id FROM ecommerce_product.products ORDER BY id ASC LIMIT 100 OFFSET 14000) page_ids
JOIN ecommerce_product.products p ON p.id=page_ids.id
LEFT JOIN ecommerce_product.categories c ON c.id=p.category_id
LEFT JOIN ecommerce_product.brands b ON b.id=p.brand_id
ORDER BY p.id ASC;
