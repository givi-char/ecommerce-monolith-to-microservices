package com.givi.ecommerce.productservice.service.impl;

import com.givi.ecommerce.productservice.dto.CategoryResponse;
import com.givi.ecommerce.productservice.mapper.CategoryMapper;
import com.givi.ecommerce.productservice.repository.CategoryRepository;
import com.givi.ecommerce.productservice.service.CategoryService;
import org.springframework.stereotype.Service;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Service
@Transactional(readOnly = true)
public class CategoryServiceImpl implements CategoryService {

    private final CategoryRepository categoryRepository;
    private final CategoryMapper categoryMapper;

    public CategoryServiceImpl(
            CategoryRepository categoryRepository,
            CategoryMapper categoryMapper
    ) {
        this.categoryRepository = categoryRepository;
        this.categoryMapper = categoryMapper;
    }

    @Override
    @Cacheable(cacheNames = "categoryLists", key = "'all'", sync = true)
    public List<CategoryResponse> getAllCategories() {
        return categoryRepository.findAll()
                .stream()
                .map(categoryMapper::toResponse)
                .toList();
    }

    @Override
    @Cacheable(cacheNames = "categoryDetails", key = "#id", unless = "#result == null")
    public Optional<CategoryResponse> getCategoryById(Long id) {
        return categoryRepository.findById(id)
                .map(categoryMapper::toResponse);
    }
}
